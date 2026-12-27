package com.kienhoang.dualsubreplay.listening

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import com.kienhoang.dualsubreplay.ui.closeSystemDialogs
import com.kienhoang.dualsubreplay.ui.saveUiEvidence
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Exercises an installed Replay UI, including nested dialogs; no test-time Github client or scores. */
class PronunciationOverviewJourneyUiTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val temp = TemporaryFolder()
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var words: PronunciationStore
    private lateinit var expressions: PronunciationStore
    private val list get() = compose.onNodeWithTag("pronunciation_overview")
    private fun tag(s: String) = compose.onNodeWithTag("pronunciation_" + s)
    private fun present(s: String) = compose.onAllNodesWithTag("pronunciation_" + s).fetchSemanticsNodes().isNotEmpty()
    private fun await(s: String) = compose.waitUntil(12_000) { present(s) }
    private fun count(n: Int) = compose.waitUntil(10_000) {
        compose.onAllNodes(hasTestTag("pronunciation_overview_count") and hasText("显示 $n / 共 5")).fetchSemanticsNodes().isNotEmpty()
    }
    private fun row(key: String) { val matcher = hasTestTag("pronunciation_overview_" + key); list.performScrollToNode(matcher); compose.onNode(matcher).assertIsDisplayed() }
    private fun top() { list.performScrollToIndex(0) }
    private fun back() { closeSystemDialogs(); Espresso.pressBack(); compose.waitForIdle() }
    private fun screenshot(name: String) {
        val width = ctx.resources.configuration.screenWidthDp
        val requested = InstrumentationRegistry.getArguments().getString("qaWidthDp")?.toIntOrNull()
        if (requested != null) assertTrue("actual width $width vs requested $requested", kotlin.math.abs(width - requested) <= 1)
        closeSystemDialogs(); compose.waitForIdle(); saveUiEvidence("replay-$name-" + width + "dp")
    }
    @Before fun isolatedMemberStates() {
        org.junit.Assume.assumeTrue("Synthetic emulator test only",
            android.os.Build.HARDWARE in setOf("ranchu", "goldfish") || android.os.Build.FINGERPRINT.startsWith("generic"))
        closeSystemDialogs()
        ctx.getSharedPreferences("pronunciation_unified_navigation", Context.MODE_PRIVATE).edit().clear().commit()
        listOf("pronunciation_v1_settings", "expression_pronunciation_v1_settings").forEach {
            ctx.getSharedPreferences(it, Context.MODE_PRIVATE).edit().putBoolean("reference", false).commit()
        }
        words = PronunciationStore.isolated(temp.newFolder("word-fixture"), listOf("bring", "orbit"))
        words.setMembership(setOf(1), "completed")
        words.setDeferred(2, true)
        expressions = PronunciationStore.isolatedExpressions(temp.newFolder("expression-fixture"))
        expressions.mergeExpressions(listOf(ExpressionPrompt("E000001", "sentence", "We can bring it home.")))
    }
    private fun show() {
        compose.setContent { MaterialTheme {
            PronunciationPoolDialog(wordStoreOverride = words, expressionStoreOverride = expressions, onClose = {})
        } }
        await("overview"); count(3)
    }
    @Test fun bothExclusionsAreIndependentAndRepresentTheActualDisplayedItems() {
        val before = words.snapshot().toString()
        show()
        val done = tag("exclude_completed"); val parked = tag("exclude_deferred")
        done.assertIsDisplayed().assertIsOn(); parked.assertIsDisplayed().assertIsOn()
        val a = done.getUnclippedBoundsInRoot(); val b = parked.getUnclippedBoundsInRoot()
        assertTrue("Both exclusions must be physically visible side by side", a.right <= b.left)
        screenshot("overview-first-frame")
        row("3"); row("4"); row("E1")  // Both excluded.
        top(); done.performClick(); count(4); done.assertIsOff(); parked.assertIsOn()
        row("1"); row("3"); row("4"); row("E1") // Exclude only the abandoned: this includes completed.
        top(); parked.performClick(); count(5); row("1"); row("2")
        top(); done.performClick(); count(4); done.assertIsOn(); parked.assertIsOff()
        row("2"); row("3"); row("4"); row("E1") // Exclude only completed, not abandoned.
        top(); parked.performClick(); count(3)
        assertEquals(before, words.snapshot().toString())
    }

    @Test fun pendingScoreIsNotUploadAndMultipleStatusesCombineWithoutUnhidingArchive() {
        val pcm = ByteBuffer.allocate(8044).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(8036).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(1).putInt(16000).putInt(32000)
            .putShort(2).putShort(16).put("data".toByteArray()).putInt(8000)
            .apply { repeat(4000) { putShort(if (it % 16 < 8) 1600 else -1600) } }.array()
        words.addAttempt(3, "", false, pcm, false)
        val ids = words.snapshot().allAttempts().mapTo(HashSet()) { it.second.getString("attempt_id") }
        words.prepareBatches(ids).forEach { words.markUploaded(it) }
        words.addAttempt(4, "", false, pcm, false)
        val before = words.snapshot().toString()
        show()
        tag("queue_CHECK_SCORE").performClick(); count(1); row("3")
        top(); tag("queue_UPLOAD").performClick(); count(2); row("3"); row("4")
        top(); tag("queue_CHECK_SCORE").performClick(); count(1); row("4")
        top(); tag("queue_UPLOAD").performClick(); count(3)
        tag("queue_RETRY").performClick(); count(0)
        tag("overview_clear_queues").performClick(); count(3)
        tag("exclude_completed").assertIsOn(); tag("exclude_deferred").assertIsOn()
        assertEquals("Exploring status must not start a transfer or manufacture a score", before, words.snapshot().toString())
    }

    @Test fun searchMeaningTrainingAndBackPreserveOriginalResultNotAnotherSetupScreen() {
        show()
        tag("overview_open_search").performClick()
        tag("overview_search").performTextInput("bring")
        count(2)
        // Dismiss the keyboard via its own IME action (not a fake search result); see text and E-number together.
        tag("overview_search").performImeAction()
        row("3"); tag("overview_3").performClick()
        await("focus_number"); tag("focus_number").assertTextEquals("3")
        await("show_meaning"); tag("show_meaning").performClick(); await("meaning")
        compose.waitUntil(8_000) {
            compose.onAllNodes(hasTestTag("pronunciation_meaning") and hasText("把某物或某人带到某个地方", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue("Single tap must reveal an actual definition", tag("meaning").fetchSemanticsNode().boundsInRoot.height > 0)
        tag("step_next").performClick()
        compose.waitUntil(8_000) { compose.onAllNodes(hasTestTag("pronunciation_focus_number") and hasText("E1")).fetchSemanticsNodes().isNotEmpty() }
        tag("focus_prompt").assertTextEquals("We can bring it home.")
        back(); await("overview"); count(2)
        tag("overview_search").assertTextContains("bring")
        row("3"); row("E1")
        top(); tag("overview_search").performTextReplacement("zzznomatch")
        count(0); tag("overview_search").performImeAction()
        tag("overview_clear_query").performClick(); count(3)
        tag("exclude_completed").assertIsOn(); tag("exclude_deferred").assertIsOn()
    }

    @Test fun shuffledMixedRoundShowsEachEligiblePromptOnceAndCanGoBackWithoutLosingFilters() {
        show()
        tag("overview_practice_options").performClick()
        tag("corpus_ALL").performClick()
        tag("order_SHUFFLE").performClick()
        tag("voice_SOLO").performClick()
        tag("practice_options_done").performScrollTo().performClick()
        tag("overview_start").performClick()
        val visited = mutableListOf<String>()
        val allowed = setOf("3", "4", "E1")
        repeat(3) { index ->
            compose.waitUntil(8_000) {
                (allowed - visited.toSet()).any { key -> compose.onAllNodes(hasTestTag("pronunciation_focus_number") and hasText(key)).fetchSemanticsNodes().isNotEmpty() }
            }
            val key = (allowed - visited.toSet()).single {
                compose.onAllNodes(hasTestTag("pronunciation_focus_number") and hasText(it)).fetchSemanticsNodes().isNotEmpty()
            }
            visited += key
            if (index < 2) tag("step_next").assertIsEnabled().performClick()
        }
        assertEquals(allowed, visited.toSet())
        tag("step_next").assertIsNotEnabled() // don't cycle, don't silently leave the filtered round.
        tag("step_previous").assertIsEnabled().performClick()
        compose.waitUntil(8_000) {
            compose.onAllNodes(hasTestTag("pronunciation_focus_number") and hasText(visited[1])).fetchSemanticsNodes().isNotEmpty()
        }
        back(); await("overview"); count(3)
        top(); tag("overview_practice_options").performClick()
        tag("order_SHUFFLE").assertIsSelected()
        tag("voice_SOLO").assertIsSelected()
        back(); tag("exclude_completed").assertIsOn(); tag("exclude_deferred").assertIsOn()
    }
}
