package com.kienhoang.dualsubreplay.listening

/** Snapshot the user's chosen (or shuffled) order once, but do not freeze recording/score status. */
internal data class PronunciationSessionDeck(
    val rows: List<PronunciationOverviewRow>,
    val listenFirst: Boolean?,
    val advanceAfterSave: Boolean,
) {
    fun route(
        anchor: PronunciationPromptKey,
        words: Map<PronunciationPromptKey, PronunciationOverviewRow>?,
        expressions: Map<PronunciationPromptKey, PronunciationOverviewRow>?,
        open: (PronunciationPromptKey) -> Unit,
    ): PronunciationFocusSession? {
        val items = rows.mapNotNull { original ->
            val live = if (original.key.expression) expressions else words
            // While a store opens, keep the initial snapshot. Once read, do not offer missing
            // records, nor a newly archived word which entered this round as active.
            if (live == null) return@mapNotNull original
            val item = live[original.key]
            when {
                item == null -> original.takeIf { it.key == anchor }
                item.key != anchor && original.membership.isEmpty() && item.membership.isNotEmpty() -> null
                else -> item
            }
        }
        val at = items.indexOfFirst { it.key == anchor }
        if (at < 0) return null
        return PronunciationFocusSession(
            previous = items.getOrNull(at - 1)?.key,
            next = items.getOrNull(at + 1)?.key,
            nextUnrecorded = nextOverviewUnrecorded(items, anchor),
            nextPractice = nextOverviewPractice(items, anchor),
            listenFirst = listenFirst,
            advanceAfterSave = advanceAfterSave,
            positionLabel = "本轮 ${at + 1}/${items.size}",
            open = open,
        )
    }
}

internal data class PronunciationFocusSession(
    val previous: PronunciationPromptKey?,
    val next: PronunciationPromptKey?,
    val nextUnrecorded: PronunciationPromptKey?,
    val nextPractice: PronunciationPromptKey?,
    val listenFirst: Boolean?,
    val advanceAfterSave: Boolean,
    val positionLabel: String,
    val open: (PronunciationPromptKey) -> Unit,
)
