package com.kienhoang.dualsubreplay.listening

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

class PronunciationExpressionHoldUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun longSentenceHoldSurvivesWaveformRecompositionAndReleasesNormally() {
        val stop = AtomicBoolean(false)
        var cancels = 0
        var recording by mutableStateOf(false)
        var peaks by mutableStateOf(List(40) { 0f })
        compose.setContent {
            MaterialTheme {
                ExpressionCaptureLayout(Modifier.fillMaxWidth().height(260.dp), details = {
                    Text("My mind went blank during the test. ".repeat(10))
                }, controls = {
                    HoldPronunciationButton(!recording, recording, if (recording) "松开保存" else "按住朗读",
                        onStart = { recording = true; stop },
                        onCancel = { cancels++ },
                        modifier = Modifier.fillMaxWidth().height(48.dp).testTag("hold"))
                    ExpressionRecordingMeter(recording, peaks)
                })
            }
        }
        val node = compose.onNodeWithTag("hold")
        val before = node.fetchSemanticsNode().boundsInRoot
        node.performTouchInput { down(center) }
        compose.runOnIdle { assertTrue(recording); peaks = List(40) { .8f } }
        assertEquals(before, node.fetchSemanticsNode().boundsInRoot)
        node.performTouchInput { advanceEventTime(2500); up() }
        compose.runOnIdle { assertTrue(stop.get()); assertEquals(0, cancels) }
    }

    @Test fun interruptedHoldCallsCancelOnceAndDoesNotSetTheSaveToken() {
        val token = AtomicBoolean()
        var starts = 0
        var cancels = 0
        var recording by mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                HoldPronunciationButton(!recording, recording, "synthetic", onStart = {
                    starts++; recording = true; token
                }, onCancel = {
                    assertSame(token, it); cancels++; recording = false
                }, modifier = Modifier.fillMaxWidth().height(48.dp).testTag("hold"))
            }
        }
        val button = compose.onNodeWithTag("hold")
        button.performTouchInput { down(center); advanceEventTime(60); cancel() }
        compose.runOnIdle {
            assertEquals(1, starts); assertEquals(1, cancels); assertFalse(token.get())
            assertFalse(recording)
        }
        // Same prompt must be immediately usable; a cancellation cannot poison the next press.
        button.performTouchInput { down(center); advanceEventTime(500); up() }
        compose.runOnIdle { assertEquals(2, starts); assertEquals(1, cancels); assertTrue(token.get()) }
    }
}
