package com.kienhoang.dualsubreplay.listening

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.kienhoang.dualsubreplay.ui.saveUiEvidence
import com.kienhoang.dualsubreplay.ui.closeSystemDialogs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Real shared word/expression entry point with isolated synthetic stores only. */
class PronunciationNavigationQaUiTest {
    @get:Rule val compose = createComposeRule()

    @Before fun dismissKnownEmulatorSystemDialog() = closeSystemDialogs()
    @get:Rule val temp = TemporaryFolder()

    @Test fun realEnglishHomeShortcutOpensOneOverviewAndBackWalksTheActualStack() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        // Use only a fresh disposable emulator. Never open a real learner's store.
        org.junit.Assume.assumeTrue(android.os.Build.FINGERPRINT.startsWith("generic") ||
            android.os.Build.HARDWARE in setOf("ranchu", "goldfish"))
        ctx.getSharedPreferences("pronunciation_unified_navigation", Context.MODE_PRIVATE).edit().clear().commit()
        ctx.getSharedPreferences("pronunciation_v1_settings", Context.MODE_PRIVATE).edit()
            .putBoolean("reference", false).commit()
        fun waitTag(tag: String) = compose.waitUntil(12_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
        fun back() {
            closeSystemDialogs()
            val command = InstrumentationRegistry.getInstrumentation().uiAutomation
                .executeShellCommand("input keyevent KEYCODE_BACK")
            android.os.ParcelFileDescriptor.AutoCloseInputStream(command).use { it.readBytes() }
            compose.waitForIdle()
        }
        compose.setContent { MaterialTheme {
            // Same component and default pronunciation callback used by DualSubApp's English homepage.
            // No synthetic callback here can accidentally manufacture a working back stack.
            EnglishHomeScreen(store = null, immersionDays = emptyList(), storeError = false,
                onRetry = {}, onVocabulary = {}, onRecall = {}, onReview = {}, onDetails = {},
                onVideo = {}, onVideoStats = {}, onSettings = {}, onTranslate = {})
        } }
        val home = compose.onNodeWithTag("english_root_home")
        val entry = hasTestTag("pronunciation_pool_open")
        home.performScrollToNode(entry)
        compose.onNode(entry).assertIsDisplayed().performClick()
        waitTag("pronunciation_overview")
        compose.onNodeWithTag("pronunciation_focus").assertDoesNotExist()
        compose.onNodeWithTag("pronunciation_overview_manage").performClick()
        waitTag("pronunciation_overview_management")
        val defaultVoice = compose.onNodeWithTag("pronunciation_manage_word_reference")
        // An inline setting must neither collapse the management sheet nor jump to practice.
        compose.waitUntil(8_000) { compose.onAllNodesWithTag("pronunciation_manage_word_reference").fetchSemanticsNodes().isNotEmpty() }
        defaultVoice.assertIsOff().performClick()
        defaultVoice.assertIsOn()
        compose.onNodeWithTag("pronunciation_overview_management").assertIsDisplayed()
        defaultVoice.performClick().assertIsOff()
        back()
        compose.onNodeWithTag("pronunciation_overview_management").assertDoesNotExist()
        waitTag("pronunciation_overview_1")
        compose.onNodeWithTag("pronunciation_overview_1").performClick()
        waitTag("pronunciation_record_hold")
        compose.onNodeWithTag("pronunciation_step_next").performClick()
        compose.waitUntil(8_000) {
            compose.onAllNodes(hasTestTag("pronunciation_focus_number") and hasText("2")).fetchSemanticsNodes().isNotEmpty()
        }
        back()
        waitTag("pronunciation_overview")
        compose.onNodeWithTag("pronunciation_focus").assertDoesNotExist()
        back()
        compose.onNodeWithTag("pronunciation_overview").assertDoesNotExist()
        compose.onNodeWithTag("pronunciation_focus").assertDoesNotExist()
        home.assertIsDisplayed()
        // A new entry still starts at the overview; it must not resurrect a hidden practice dialog.
        compose.onNode(entry).performClick()
        waitTag("pronunciation_overview")
        compose.onNodeWithTag("pronunciation_overview_close").performClick()
        home.assertIsDisplayed()
    }

    @Test fun focusOverviewAndCrossTypeReturnKeepStableIdsAndDoNotAwardPractice() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        // These are isolated test-device preferences, not any user's account.
        context.getSharedPreferences("pronunciation_v1_settings", Context.MODE_PRIVATE).edit()
            .putBoolean("reference", false).commit()
        context.getSharedPreferences("expression_pronunciation_v1_settings", Context.MODE_PRIVATE).edit()
            .putBoolean("reference", false).commit()
        context.getSharedPreferences("pronunciation_unified_navigation", Context.MODE_PRIVATE).edit()
            .clear().putString("overview_layout", "LIST").putString("overview_sort", "NUMBER").commit()
        val words = PronunciationStore.isolated(temp.newFolder("words"), core360Roster())
        val expressions = PronunciationStore.isolatedExpressions(temp.newFolder("expressions"))
        val short = "I can make it."
        val long = "She took a moment and explained what had happened, then asked us to wait until the next train arrived. ".repeat(4).trim()
        expressions.mergeExpressions((1..50).map { number ->
            ExpressionPrompt("E" + number.toString().padStart(6, '0'),
                if (number % 2 == 0) "sentence" else "phrase",
                when (number) { 1 -> short; 2 -> long; else -> "Synthetic expression number $number." })
        })
        val originalWords = words.snapshot().toString()
        val originalExpressions = expressions.snapshot().toString()
        compose.setContent {
            MaterialTheme {
                PronunciationPoolDialog(wordStoreOverride = words, expressionStoreOverride = expressions,
                    initialRoute = PronunciationPromptKey(false, 1), onClose = {})
            }
        }
        fun waitTag(tag: String) = compose.waitUntil(timeoutMillis = 8_000) {
            compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
        fun focus(number: String, text: String, holdTag: String) {
            compose.waitUntil(timeoutMillis = 8_000) {
                compose.onAllNodes(hasTestTag("pronunciation_focus_number") and hasText(number))
                    .fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("pronunciation_focus_number").assertTextEquals(number)
            compose.onNodeWithTag("pronunciation_focus_prompt").assertTextEquals(text)
            compose.onNodeWithTag(holdTag).assertIsDisplayed()
            compose.onNodeWithTag("pronunciation_overview").assertDoesNotExist()
        }
        fun snapshot(name: String, contentTag: String) {
            // The managed emulator can display an OS System UI ANR modal while the app
            // remains functional. Capture both actual window and rendered app content.
            closeSystemDialogs()
            compose.waitForIdle()
            saveUiEvidence(name)
            saveUiEvidence(name + "-content", compose.onNodeWithTag(contentTag).captureToImage())
        }
        fun openOverview() {
            compose.onNodeWithTag("pronunciation_open_overview").performClick()
            waitTag("pronunciation_overview")
        }

        focus("1", "driver", "pronunciation_record_hold")
        snapshot("replay-pronunciation-focus-word", "pronunciation_focus")
        openOverview()
        waitTag("pronunciation_overview_1")
        compose.onNodeWithTag("pronunciation_overview_1").assertIsDisplayed()
        snapshot("replay-pronunciation-overview-words", "pronunciation_overview")
        compose.onNodeWithText("到表达").performClick()
        waitTag("pronunciation_overview_E1")
        compose.onNodeWithTag("pronunciation_overview_E1").assertIsDisplayed()
        val savedAnchor = compose.onNodeWithTag("pronunciation_overview_E1").fetchSemanticsNode().boundsInRoot.top
        val shortRow = compose.onNodeWithTag("pronunciation_overview_E1").fetchSemanticsNode().boundsInRoot.height
        val longRow = compose.onNodeWithTag("pronunciation_overview_E2").fetchSemanticsNode().boundsInRoot.height
        assertTrue("Long preview must not consume the whole overview: $longRow vs $shortRow", longRow <= shortRow * 1.8f)
        snapshot("replay-pronunciation-overview-expressions", "pronunciation_overview")
        compose.onNodeWithTag("pronunciation_overview_E1").performClick()
        focus("E1", short, "expression_record_hold")
        val firstBounds = compose.onNodeWithTag("expression_record_hold").fetchSemanticsNode().boundsInRoot
        snapshot("replay-pronunciation-focus-expression", "pronunciation_focus")
        compose.onNodeWithTag("pronunciation_step_next").performClick()
        focus("E2", long, "expression_record_hold")
        val longBounds = compose.onNodeWithTag("expression_record_hold").fetchSemanticsNode().boundsInRoot
        assertEquals("Short and long sentence must share the same anchored controls", firstBounds, longBounds)
        snapshot("replay-pronunciation-focus-long", "pronunciation_focus")
        openOverview()
        compose.waitUntil(8_000) {
            val returned = compose.onAllNodesWithTag("pronunciation_overview_E1").fetchSemanticsNodes().singleOrNull()
            returned != null && kotlin.math.abs(returned.boundsInRoot.top - savedAnchor) < 3f
        }
        // Reopening the overview is not a third page on the stack. Its close action
        // should leave the exercise, not reopen E2; that path is covered via the real home below.
        compose.onNodeWithTag("pronunciation_focus").assertDoesNotExist()
        compose.onNodeWithText("到开头").performClick()
        waitTag("pronunciation_overview_1")
        compose.onNodeWithTag("pronunciation_overview_1").performClick()
        focus("1", "driver", "pronunciation_record_hold")

        // Navigation and inspecting a prompt are not practice or completion.
        assertEquals(originalWords, words.snapshot().toString())
        assertEquals(originalExpressions, expressions.snapshot().toString())
    }
    @Test fun ordinaryEntryStartsAtOverviewAndSupportsLayoutsAndNextUnrecorded() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        context.getSharedPreferences("pronunciation_unified_navigation", Context.MODE_PRIVATE).edit()
            .putBoolean("expression", false).clear().putString("overview_layout", "LIST")
            .putString("overview_sort", "NUMBER").commit()
        context.getSharedPreferences("pronunciation_v1_settings", Context.MODE_PRIVATE).edit()
            .putBoolean("reference", false).commit()
        val words = PronunciationStore.isolated(temp.newFolder("overview-words"), core360Roster())
        val expressions = PronunciationStore.isolatedExpressions(temp.newFolder("overview-expressions"))
        expressions.mergeExpressions(listOf(ExpressionPrompt("E000001", "sentence", "I can make it.")))
        val before = words.snapshot().toString()
        compose.setContent { MaterialTheme {
            PronunciationPoolDialog(wordStoreOverride = words, expressionStoreOverride = expressions, onClose = {})
        } }
        compose.waitUntil(timeoutMillis = 8_000) { compose.onAllNodesWithTag("pronunciation_overview").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("pronunciation_focus").assertDoesNotExist()
        for (layout in listOf("TABLE", "GROUP", "GRID", "LIST")) {
            compose.onNodeWithTag("pronunciation_overview_view_options").performClick()
            compose.onNodeWithTag("pronunciation_layout_" + layout).performClick()
        }
        compose.waitUntil(timeoutMillis = 8_000) {
            compose.onAllNodes(hasTestTag("pronunciation_overview_next_unrecorded") and isEnabled())
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("pronunciation_overview_next_unrecorded").performClick()
        compose.waitUntil(timeoutMillis = 8_000) { compose.onAllNodesWithTag("pronunciation_focus_number").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("pronunciation_focus_number").assertTextEquals("1")
        compose.onNodeWithText("更多").assertDoesNotExist()
        compose.onNodeWithTag("pronunciation_step_next").performClick()
        compose.waitUntil(8_000) {
            compose.onAllNodes(hasTestTag("pronunciation_focus_number") and hasText("2")).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(before, words.snapshot().toString())
    }
}
