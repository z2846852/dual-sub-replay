package com.kienhoang.dualsubreplay.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.text.TextRange
import com.kienhoang.dualsubreplay.ui.theme.DualSubTheme
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Stable viewports and independent reading positions, even while new translations arrive. */
class LiveTranslationInteractionUiTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun loadingFailureAndLongResultsDoNotMoveThePanelsOrStealFocus() {
        val allowLongResults = CompletableDeferred<Unit>()
        val allowError = CompletableDeferred<Unit>()
        show { target, input ->
            val result = when {
                "失败" in input -> {
                    allowError.await()
                    error("测试翻译服务暂时不可用")
                }
                "大量" in input -> {
                    allowLongResults.await()
                    longText("Long-$target")
                }
                else -> "Short-$target"
            }
            SelectedTranslation(result, "Test")
        }
        editor().performClick()
        editor().performTextReplacement("Start 听写")
        waitForText("Short-en")
        waitForText("Short-zh")
        val start = panelBounds()
        assertTrue(start[0].bottom <= start[1].top && start[1].bottom <= start[2].top)

        editor().performTextReplacement("Long 大量输入")
        assertEquals(start, panelBounds())
        assertTrue(hasText("Short-en"))
        assertTrue(hasText("Short-zh"))
        editor().assertIsFocused()
        val originalSelection = TextRange(0, 4)
        editor().performTextInputSelection(originalSelection)
        allowLongResults.complete(Unit)
        waitForText("Long-en")
        waitForText("Long-zh")
        assertEquals(start, panelBounds())
        editor().assertIsFocused()
        assertEquals(originalSelection, editor().fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange])

        editor().performTextReplacement("Err 失败")
        allowError.complete(Unit)
        waitForText("翻译未完成，可重试")
        assertTrue(hasText("Long-en"))
        assertTrue(hasText("Long-zh"))
        assertEquals(start, panelBounds())
        editor().assertIsFocused()
    }

    @Test
    fun englishHistoryDoesNotPullChineseOrTheEditorAndWaitsForReturnToLatest() {
        show { target, input ->
            val revision = if ("更新" in input) "New" else "Old"
            SelectedTranslation(longText("$revision-$target"), "Test")
        }
        editor().performClick()
        editor().performTextReplacement("Read 上面历史")
        waitForText("Old-en")
        waitForText("Old-zh")
        compose.waitUntil(5_000L) { scrollOffset("en") > 0f }
        val layout = panelBounds()
        val englishTail = scrollOffset("en")
        val chineseTail = scrollOffset("zh")

        scroll("en").performTouchInput { swipeDown(durationMillis = 350L) }
        compose.waitUntil(5_000L) { scrollOffset("en") < englishTail }
        val englishHistory = scrollOffset("en")
        assertEquals(chineseTail, scrollOffset("zh"), .5f)
        assertEquals(layout, panelBounds())

        editor().performTextReplacement("Next 更新")
        waitForText("New-zh")
        compose.waitUntil(5_000L) {
            compose.onAllNodesWithTag("live_translate_en_latest", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(hasText("Old-en"))
        assertTrue(!hasText("New-en"))
        assertEquals(englishHistory, scrollOffset("en"), 1f)
        assertEquals(layout, panelBounds())
        editor().assertIsFocused()

        compose.onNodeWithTag("live_translate_en_latest", useUnmergedTree = true).performClick()
        waitForText("New-en")
        assertEquals(layout, panelBounds())
    }

    private fun show(translate: suspend (String, String) -> SelectedTranslation) {
        compose.setContent {
            DualSubTheme {
                Surface(Modifier.fillMaxSize()) {
                    LiveBilingualTranslatePane(
                        choice = GOOGLE_TRANSLATION_CHOICE,
                        modifier = Modifier.fillMaxSize(),
                        translateForTest = translate,
                    )
                }
            }
        }
    }

    private fun editor() = compose.onNodeWithTag("live_translate_input", useUnmergedTree = true)

    private fun scroll(language: String) =
        compose.onNodeWithTag("live_translate_${language}_scroll", useUnmergedTree = true)

    private fun scrollOffset(language: String): Float =
        scroll(language).fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()

    private fun panelBounds(): List<Rect> =
        listOf("live_translate_en", "live_translate_zh", "live_translate_editor").map {
            compose.onNodeWithTag(it, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        }

    private fun hasText(part: String): Boolean =
        compose.onAllNodesWithText(part, substring = true, useUnmergedTree = true)
            .fetchSemanticsNodes().isNotEmpty()

    private fun waitForText(part: String) = compose.waitUntil(5_000L) { hasText(part) }

    private fun longText(marker: String): String =
        (1..50).joinToString("\n") { "$marker line $it" }
}
