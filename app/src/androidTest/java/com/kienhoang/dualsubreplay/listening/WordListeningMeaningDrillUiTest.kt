package com.kienhoang.dualsubreplay.listening

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.click
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import com.kienhoang.dualsubreplay.ui.theme.DualSubTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class WordListeningMeaningDrillUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun restoredCorrectAnswerStaysOnScreenAndResetKeepsSpelling() {
        val q = WordListeningQuestion("help", "Right meaning", null, listOf("Wrong meaning", "Right meaning", "Other meaning", "Last meaning"))
        val state = WordDrillState().input(q, "help").choose(q, "Wrong meaning").choose(q, "Right meaning")
        var advances = 0
        compose.setContent {
            DualSubTheme {
                WordListeningMeaningDrill(q, Modifier.fillMaxSize(), definitionFor = { null },
                    savedAttempt = WordDrillAttempt("help", state), onAttemptChanged = {},
                    playReference = { _, completed -> completed(true) }, onNext = { advances++ })
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.onNodeWithText("词义正确").assertExists()
        compose.onNodeWithText("本次词义：正确 1 · 错误 1").assertExists()
        compose.runOnIdle { assertEquals(0, advances) }
        compose.onNodeWithTag("word_drill_reset_choices").performScrollTo().performClick()
        compose.onNodeWithText("选英文释义").assertExists()
        compose.onNodeWithText("本次词义：正确 0 · 错误 0").assertExists()
    }

    @Test fun tappingOptionTextAnswersAndHoldingTheWordOpensLookupOnly() {
        val q = WordListeningQuestion("help", "Assist", null, listOf("Leave", "Assist", "Move", "Own"))
        var lookup = ""
        var saved: WordDrillAttempt? = null
        compose.setContent {
            DualSubTheme {
                WordListeningMeaningDrill(q, Modifier.fillMaxSize(), definitionFor = { null },
                    savedAttempt = WordDrillAttempt("help", WordDrillState(recalled = true)),
                    onAttemptChanged = { saved = it }, onLookupWord = { lookup = it }, onNext = {})
            }
        }
        compose.onNodeWithText("Move", useUnmergedTree = true).performScrollTo()
            .performTouchInput { longClick(center) }
        compose.runOnIdle { assertEquals("Move", lookup); assertEquals(null, saved) }
        compose.onNodeWithText("Leave", useUnmergedTree = true).performScrollTo()
            .performTouchInput { click(center) }
        compose.runOnIdle { assertEquals(setOf("Leave"), saved?.state?.wrong) }
    }

    @Test fun compactViewportScrollsCardActionsAndProgressTogether() {
        val q = WordListeningQuestion("help", "Assist", null, listOf("Leave", "Assist", "Move", "Own"))
        compose.setContent {
            DualSubTheme {
                // Model the reduced viewport left by the software keyboard.
                Box(Modifier.height(150.dp)) {
                    WordListeningMeaningDrill(q, Modifier.fillMaxSize(), onBack = {},
                        definitionFor = { null },
                        savedAttempt = WordDrillAttempt("help", WordDrillState(recalled = true)),
                        afterCard = { Text("课程进度", Modifier.testTag("progress_probe")) },
                        onNext = {})
                }
            }
        }
        for (tag in listOf("word_drill_input", "word_drill_back", "word_drill_reveal", "progress_probe")) {
            compose.onNode(hasTestTag(tag) and hasAnyAncestor(hasTestTag("word_drill_scroll")),
                useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        }
    }

    @Test fun autoplayTypingUnlocksChoicesOnlyAndCorrectMeaningAdvances() {
        val played = java.util.concurrent.CopyOnWriteArrayList<String>()
        val questions = listOf("help", "hear").map { word ->
            WordListeningQuestion(word, "Right meaning", null, listOf("Wrong meaning", "Right meaning", "Other meaning", "Last meaning"))
        }
        compose.setContent {
            var index by remember { mutableIntStateOf(0) }
            DualSubTheme {
                WordListeningMeaningDrill(questions[index], Modifier.fillMaxSize(), definitionFor = { null },
                    playReference = { word, completed -> played.add(word); completed(true) },
                    onNext = { index = 1 })
            }
        }
        compose.runOnIdle { assertEquals(listOf("help"), played) }
        compose.onNodeWithTag("word_drill_input").assertExists().performTextReplacement(" Help. ")
        compose.onNodeWithText("选英文释义").assertExists()
        compose.runOnIdle { assertEquals(listOf("help"), played) }
        compose.onNodeWithTag("word_drill_option_0").performScrollTo().performClick()
        compose.onNodeWithText("这项不对，再选一次。").assertExists()
        compose.runOnIdle { assertEquals(listOf("help"), played) }
        compose.onNodeWithTag("word_drill_option_1").performScrollTo().performClick()
        compose.waitUntil(timeoutMillis = 5_000) { played.size >= 2 }
        compose.runOnIdle { assertEquals(listOf("help", "hear"), played) }
    }
    @Test fun failedAudioKeepsDraftAndOnlySuccessfulRetryUnlocksChoices() {
        val q = WordListeningQuestion("help", "Assist", null, listOf("Leave", "Assist", "Move", "Own"))
        val completions = java.util.concurrent.CopyOnWriteArrayList<(Boolean) -> Unit>()
        var saved: WordDrillAttempt? = null
        compose.setContent {
            DualSubTheme {
                WordListeningMeaningDrill(q, Modifier.fillMaxSize(), definitionFor = { null },
                    onAttemptChanged = { saved = it },
                    playReference = { _, completed -> completions.add(completed) }, onNext = {})
            }
        }
        compose.waitUntil(timeoutMillis = 5_000) { completions.size == 1 }
        compose.onNodeWithTag("word_drill_input").performTextReplacement("help")
        compose.runOnIdle {
            assertEquals("help", saved?.typed)
            assertEquals(false, saved?.state?.recalled)
            completions[0](false)
        }
        compose.onNodeWithText("音频没播出来，点「重听」再试；已输入的文字会保留。").assertExists()
        compose.onNodeWithTag("word_drill_option_1").assertDoesNotExist()
        compose.onNodeWithTag("word_drill_listen").performClick()
        compose.waitUntil(timeoutMillis = 5_000) { completions.size == 2 }
        compose.runOnIdle {
            // A delayed completion from an old attempt cannot mark the new playback as heard.
            completions[0](true)
            assertEquals(false, saved?.state?.recalled)
            completions[1](true)
        }
        compose.onNodeWithTag("word_drill_option_1").assertExists()
        compose.runOnIdle { assertEquals(true, saved?.state?.recalled) }
    }

}
