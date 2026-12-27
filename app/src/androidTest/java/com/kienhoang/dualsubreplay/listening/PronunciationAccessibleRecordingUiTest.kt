package com.kienhoang.dualsubreplay.listening

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class PronunciationAccessibleRecordingUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun accessibilityActivationCanStartThenSaveWithoutAHold() {
        var recording by mutableStateOf(false)
        var starts = 0
        val token = AtomicBoolean(false)
        compose.setContent {
            MaterialTheme {
                HoldPronunciationButton(!recording, recording, "录音",
                    onStart = { starts++; recording = true; token }, onCancel = { fail("unexpected cancellation") },
                    modifier = Modifier.testTag("accessible_hold"))
            }
        }
        val target = compose.onNodeWithTag("accessible_hold")
        target.performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { assertEquals(1, starts); assertFalse(token.get()) }
        target.performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { assertEquals(1, starts); assertTrue(token.get()) }
    }
}
