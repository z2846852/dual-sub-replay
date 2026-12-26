package com.kienhoang.dualsubreplay.listening

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextReplacement
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class RecallDraftUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun unfinishedDraftSurvivesLeavingTheCardAndChangingLinesWithoutGrading() {
        val pack = ListeningPack("test", "Synthetic dialogue", "A1",
            listOf(ListeningLine("a", "A", "I was thinking about it yesterday.", ""),
                ListeningLine("b", "B", "That is an entirely different sentence.", "")))
        val saved = mutableMapOf<String, String>()
        var selected by mutableIntStateOf(0)
        var visible by mutableStateOf(true)
        var checks = 0
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (visible) ListeningRecallCard(
                        pack = pack, lineIndex = selected,
                        progressByLine = pack.lines.map { RecallLineProgress(draft = saved[it.id]) },
                        playback = ListeningPlaybackState(), previousIndex = null, nextIndex = null,
                        wrongOnly = false, autoNext = false,
                        onSetAutoNext = {}, onAutoAdvance = {}, onToggleWrongOnly = {}, onPlayLine = {},
                        onCheck = { _, _ -> checks++; "synthetic" }, existingAttemptId = null,
                        causeScopes = emptyMap(), onSetCauses = { _, _, _ -> }, onHint = {},
                        onSaveDraft = { owner, line, answer ->
                            assertEquals(pack.id, owner.id)
                            saved[line.id] = answer
                        }, onSaveInsight = { _, _, _ -> }, onOpenReview = {},
                        onOpenRaw = { _, _ -> }, onTryLocal = {}, onWordTap = { _, _ -> },
                    )
                }
            }
        }
        compose.onNodeWithTag("recall_answer").performTextReplacement("I was")
        compose.runOnIdle { visible = false }
        compose.runOnIdle {
            assertEquals("I was", saved["a"])
            assertEquals(null, saved["b"])
            visible = true
        }
        compose.onNodeWithTag("recall_answer").assertTextContains("I was")
        compose.onNodeWithTag("recall_answer").performTextReplacement("I was thinking")
        compose.runOnIdle { selected = 1 }
        compose.onNodeWithTag("recall_answer").performTextReplacement("That is")
        compose.runOnIdle { selected = 0 }
        compose.onNodeWithTag("recall_answer").assertTextContains("I was thinking")
        compose.runOnIdle {
            assertEquals("That is", saved["b"])
            assertEquals(0, checks)
        }
    }
}
