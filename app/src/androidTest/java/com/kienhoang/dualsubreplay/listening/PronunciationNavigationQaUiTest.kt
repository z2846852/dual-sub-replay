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

    @Test fun focusOverviewAndCrossTypeReturnKeepStableIdsAndDoNotAwardPractice() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        // These are isolated test-device preferences, not any user's account.
        context.getSharedPreferences("pronunciation_v1_settings", Context.MODE_PRIVATE).edit()
            .putBoolean("reference", false).commit()
        context.getSharedPreferences("expression_pronunciation_v1_settings", Context.MODE_PRIVATE).edit()
            .putBoolean("reference", false).commit()
        context.getSharedPreferences("pronunciation_unified_navigation", Context.MODE_PRIVATE).edit()
            .putString("overview_layout", "LIST").putString("overview_sort", "NUMBER").commit()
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
        val shortRow = compose.onNodeWithTag("pronunciation_overview_E1").fetchSemanticsNode().boundsInRoot.height
        val longRow = compose.onNodeWithTag("pronunciation_overview_E2").fetchSemanticsNode().boundsInRoot.height
        assertTrue("Long preview must not consume the whole overview: $longRow vs $shortRow", longRow <= shortRow * 1.8f)
        snapshot("replay-pronunciation-overview-expressions", "pronunciation_overview")
        compose.onNodeWithTag("pronunciation_overview_E1").performClick()
        focus("E1", short, "expression_record_hold")
        val firstBounds = compose.onNodeWithTag("expression_record_hold").fetchSemanticsNode().boundsInRoot
        snapshot("replay-pronunciation-focus-expression", "pronunciation_focus")
        compose.onNodeWithText("下一条").performClick()
        focus("E2", long, "expression_record_hold")
        val longBounds = compose.onNodeWithTag("expression_record_hold").fetchSemanticsNode().boundsInRoot
        assertEquals("Short and long sentence must share the same anchored controls", firstBounds, longBounds)
        snapshot("replay-pronunciation-focus-long", "pronunciation_focus")
        openOverview()
        compose.onNodeWithTag("pronunciation_overview_close").performClick()
        focus("E2", long, "expression_record_hold")
        openOverview()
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
            .putBoolean("expression", false).putString("overview_layout", "LIST")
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
        compose.onNodeWithTag("pronunciation_layout_TABLE").performClick()
        compose.onNodeWithTag("pronunciation_layout_GROUP").performClick()
        compose.onNodeWithTag("pronunciation_layout_LIST").performClick()
        compose.waitUntil(timeoutMillis = 8_000) {
            compose.onAllNodes(hasTestTag("pronunciation_overview_next_unrecorded") and isEnabled())
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("pronunciation_overview_next_unrecorded").performClick()
        compose.waitUntil(timeoutMillis = 8_000) { compose.onAllNodesWithTag("pronunciation_focus_number").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("pronunciation_focus_number").assertTextEquals("1")
        compose.onNodeWithText("更多").assertDoesNotExist()
        compose.onNodeWithText("下一个未录").performClick()
        compose.onNodeWithTag("pronunciation_focus_number").assertTextEquals("2")
        assertEquals(before, words.snapshot().toString())
    }
}
