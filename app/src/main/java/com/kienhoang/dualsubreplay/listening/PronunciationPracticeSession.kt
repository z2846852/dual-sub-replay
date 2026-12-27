package com.kienhoang.dualsubreplay.listening

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
private fun liveSessionRows(store: PronunciationStore?, expression: Boolean): Map<PronunciationPromptKey, PronunciationOverviewRow>? {
    var rows by remember(store) { mutableStateOf<Map<PronunciationPromptKey, PronunciationOverviewRow>?>(null) }
    LaunchedEffect(store) {
        if (store == null) return@LaunchedEffect
        store.changes.collect {
            rows = withContext(Dispatchers.IO) {
                store.snapshot().pronunciationOverviewRows(expression).associateBy { it.key }
            }
        }
    }
    return rows
}

@Composable
internal fun currentPronunciationSession(
    deck: PronunciationSessionDeck, anchor: PronunciationPromptKey,
    words: PronunciationStore?, expressions: PronunciationStore?, open: (PronunciationPromptKey) -> Unit,
): PronunciationFocusSession? {
    val wordRows = liveSessionRows(words, false)
    val expressionRows = liveSessionRows(expressions, true)
    return remember(deck, anchor, wordRows, expressionRows, open) {
        deck.route(anchor, wordRows, expressionRows, open)
    }
}
