package com.kienhoang.dualsubreplay.listening

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import com.kienhoang.dualsubreplay.ui.theme.DualSubTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class WordListeningMeaningDrillUiTest {
    @get:Rule val compose = createComposeRule()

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
}
