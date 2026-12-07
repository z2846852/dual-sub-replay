package com.kienhoang.dualsubreplay.listening

import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import kotlinx.coroutines.delay

internal const val RECALL_CORRECT_FEEDBACK_MS = 650L

/** Both drills keep the native text/keyboard-dictation input; each supplies its own grading result. */
@Composable
internal fun PracticeRecallInput(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    matched: Boolean,
    modifier: Modifier = Modifier,
    matchedStroke: Color = MaterialTheme.colorScheme.tertiary,
    singleLine: Boolean = false,
    maxLines: Int = 3,
    readOnly: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
    onDone: () -> Unit,
    trailingIcon: (@Composable () -> Unit)? = null,
) {
    OutlinedTextField(
        value = value, onValueChange = onValueChange, modifier = modifier,
        placeholder = { Text(placeholder) }, singleLine = singleLine, maxLines = maxLines,
        readOnly = readOnly, keyboardOptions = keyboardOptions,
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = if (matched) matchedStroke else MaterialTheme.colorScheme.primary,
            unfocusedBorderColor = if (matched) matchedStroke else MaterialTheme.colorScheme.outline,
            focusedContainerColor = if (matched) MaterialTheme.colorScheme.tertiaryContainer else Color.Transparent,
            unfocusedContainerColor = if (matched) MaterialTheme.colorScheme.tertiaryContainer else Color.Transparent,
        ),
        trailingIcon = trailingIcon,
    )
}

/** One delay per current item. Changing item, undoing the pass or leaving cancels pending advance. */
@Composable
internal fun PracticeAdvanceAfterFeedback(itemKey: Any, ready: Boolean, onAdvance: () -> Unit) {
    val advance by rememberUpdatedState(onAdvance)
    LaunchedEffect(itemKey, ready) {
        if (ready) {
            delay(RECALL_CORRECT_FEEDBACK_MS)
            advance()
        }
    }
}
