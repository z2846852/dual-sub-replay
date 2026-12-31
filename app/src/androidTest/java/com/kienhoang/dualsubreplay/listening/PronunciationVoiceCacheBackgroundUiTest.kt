package com.kienhoang.dualsubreplay.listening

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** Real Android foreground service and notification actions; fake speech transport avoids any
 * network/Google quota or personal question data. The page and service are the production path. */
class PronunciationVoiceCacheBackgroundUiTest {
    @get:Rule val compose = createComposeRule()
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = inst.targetContext
    private val manager get() = ctx.getSystemService(NotificationManager::class.java)

    private class Fixture(initial: Set<String> = emptySet(), val blockLast: Boolean = false, val gate: CompletableDeferred<Unit>? = null) : PracticeVoiceBackend {
        private val ready = ConcurrentHashMap.newKeySet<String>().also { it.addAll(initial) }
        val requests = CopyOnWriteArrayList<String>()
        override fun prompts() = linkedSetOf("cache-fixture-word") to linkedSetOf("cache fixture phrase")
        override fun cached(text: String) = text in ready
        override suspend fun download(text: String, onFailure: (String) -> Unit): Boolean {
            requests.add(text)
            gate?.await()
            if (blockLast && text.contains("phrase")) awaitCancellation()
            ready.add(text)
            return true
        }
    }
    private fun notice() = manager.activeNotifications.singleOrNull {
        it.id == PronunciationVoiceCacheDownloadService.NOTICE
    }?.notification
    private fun resultNotice() = manager.activeNotifications.singleOrNull {
        it.id == PronunciationVoiceCacheDownloadService.RESULT_NOTICE
    }?.notification

    private fun waitFor(message: String, predicate: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 15_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (predicate()) return
            SystemClock.sleep(80)
        }
        assertTrue(message, predicate())
    }

    @Before fun grantNotifications() {
        org.junit.Assume.assumeTrue("Synthetic emulator test only",
            Build.HARDWARE in setOf("ranchu", "goldfish") || Build.FINGERPRINT.startsWith("generic"))
        if (Build.VERSION.SDK_INT >= 33) inst.uiAutomation.grantRuntimePermission(
            ctx.packageName, Manifest.permission.POST_NOTIFICATIONS,
        )
        manager.cancel(PronunciationVoiceCacheDownloadService.NOTICE)
        manager.cancel(PronunciationVoiceCacheDownloadService.RESULT_NOTICE)
    }

    @After fun cleanup() {
        if (PronunciationVoiceCache.state.value.running) {
            notice()?.actions?.firstOrNull()?.actionIntent?.send()
            waitFor("Test task must stop") { !PronunciationVoiceCache.state.value.running }
        }
        manager.cancel(PronunciationVoiceCacheDownloadService.NOTICE)
        manager.cancel(PronunciationVoiceCacheDownloadService.RESULT_NOTICE)
        PronunciationVoiceCache.installTestBackend(null)
    }

    @Test fun startedFromPageSurvivesHomeAndPausesFromNotification() {
        val fixture = Fixture(blockLast = true)
        PronunciationVoiceCache.installTestBackend(fixture)
        val showCache = mutableStateOf(true)
        compose.setContent { MaterialTheme {
            if (showCache.value) PracticeVoiceCacheBar() else Text("练习页面")
        } }
        compose.onNodeWithTag("pronunciation_cache_refresh").performClick()
        waitFor("real foreground notification must show one of two completed") {
            val n = notice()
            n != null && n.flags and Notification.FLAG_ONGOING_EVENT != 0 &&
                n.extras.getInt(Notification.EXTRA_PROGRESS_MAX) == 2 &&
                n.extras.getInt(Notification.EXTRA_PROGRESS) == 1 &&
                fixture.requests.size == 2
        }
        compose.runOnIdle { showCache.value = false }
        compose.onNodeWithText("练习页面").assertIsDisplayed()
        // Use the real Android Home key rather than cancelling a composable coroutine.
        ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand("input keyevent KEYCODE_HOME"))
            .use { it.readBytes() }
        waitFor("foreground cache job must still run when the app leaves foreground") {
            PronunciationVoiceCache.state.value.running && notice()?.actions?.isNotEmpty() == true
        }
        val pause = requireNotNull(notice()?.actions?.firstOrNull())
        pause.actionIntent.send()
        waitFor("notification action must actually stop the job and leave a result notification") {
            !PronunciationVoiceCache.state.value.running &&
                notice() == null && resultNotice()?.let { it.flags and Notification.FLAG_ONGOING_EVENT == 0 } == true
        }
        assertTrue(resultNotice()!!.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("暂停"))
        assertTrue(fixture.cached("cache-fixture-word"))
        assertFalse(fixture.cached("cache fixture phrase"))
        assertEquals(1, PronunciationVoiceCache.state.value.done)
        assertTrue(PronunciationVoiceCache.state.value.message.contains("暂停"))
    }

    @Test fun homeKeyThenNewFilesAndTimestampedNotification() {
        val gate = CompletableDeferred<Unit>()
        val fixture = Fixture(gate = gate)
        PronunciationVoiceCache.installTestBackend(fixture)
        compose.setContent { MaterialTheme { PracticeVoiceCacheBar() } }
        compose.onNodeWithTag("pronunciation_cache_refresh").performClick()
        waitFor("request started in the foreground") {
            !VoiceVisibility.background.value && fixture.requests.size == 1
        }
        ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand("input keyevent KEYCODE_HOME"))
            .use { it.readBytes() }
        waitFor("notification acknowledges actual background transition") {
            VoiceVisibility.background.value && notice()?.extras?.getCharSequence(Notification.EXTRA_TITLE)
                ?.toString()?.contains("后台") == true
        }
        val firstTitle = notice()!!.extras.getCharSequence(Notification.EXTRA_TITLE).toString()
        waitFor("timestamp advances even without progress") {
            notice()?.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.let { it != firstTitle } == true
        }
        assertEquals(0, PronunciationVoiceCache.state.value.done)
        gate.complete(Unit)
        waitFor("new requests, saves and final notification after Home") {
            val result = PronunciationVoiceCache.state.value
            val detail = resultNotice()?.extras?.getCharSequence(Notification.EXTRA_BIG_TEXT).toString()
            !result.running && result.done == 2 && result.run.backgroundCount == 2 &&
                detail.contains("后台累计 +2") && detail.contains("成功 " + voiceTime(result.run.lastSuccess))
        }
        assertEquals(2, fixture.requests.size)
    }

    @Test fun speedDialogChangesRunningQueueAndSavesSetting() {
        val fixture = Fixture()
        val original = VoiceCachePacing.get(ctx).interval.value
        try {
            VoiceCachePacing.save(ctx, 60_000)
            PronunciationVoiceCache.installTestBackend(fixture)
            compose.setContent { MaterialTheme { PracticeVoiceCacheBar() } }
            compose.onNodeWithTag("pronunciation_cache_refresh").performClick()
            waitFor("queue is in user-controlled interval") {
                PronunciationVoiceCache.state.value.phase == VoicePhase.WAIT
            }
            compose.onNodeWithTag("cache_speed").performClick()
            compose.onNodeWithText("200 ms").performClick()
            compose.onNodeWithTag("apply_cache_gap").performClick()
            waitFor("change shortens current wait without restarting the service") {
                !PronunciationVoiceCache.state.value.running && fixture.requests.size == 2
            }
            assertEquals(200L, ctx.getSharedPreferences("google_voice_cache", 0).getLong("interval_ms", -1))
        } finally {
            VoiceCachePacing.save(ctx, original)
        }
    }

    @Test fun retryUsesSavedClipsAndNotificationReportsComplete() {
        val fixture = Fixture(initial = setOf("cache-fixture-word"))
        PronunciationVoiceCache.installTestBackend(fixture)
        compose.setContent { MaterialTheme { PracticeVoiceCacheBar() } }
        compose.onNodeWithTag("pronunciation_cache_refresh").performClick()
        waitFor("actual completion, not a mere progress label") {
            !PronunciationVoiceCache.state.value.running &&
                PronunciationVoiceCache.state.value.done == 2 &&
                notice() == null && resultNotice()?.let { it.flags and Notification.FLAG_ONGOING_EVENT == 0 } == true
        }
        assertEquals(listOf("cache fixture phrase"), fixture.requests.toList())
        assertTrue(resultNotice()!!.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("2/2"))
        assertTrue(PronunciationVoiceCache.state.value.message.contains("全部"))
        compose.onNodeWithTag("pronunciation_voice_cache").assertIsDisplayed()
    }
}
