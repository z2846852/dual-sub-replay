package com.kienhoang.dualsubreplay.listening

import android.content.Context
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * A just-completed 360 item can be persisted in course preferences before its asynchronous
 * outbox event commits. Only use existing explicit completion timestamps; never count opens,
 * a cursor, or legacy completion flags without a timestamp as today's activity.
 */
internal fun core360CompletionIdsByDate(
    preferences: Map<String, *>,
    enrolledWords: Set<String>,
    now: Instant = Instant.now(),
    zone: ZoneId = OverviewStats.learningZone,
): Map<LocalDate, Set<String>> {
    val rows = mutableMapOf<LocalDate, MutableSet<String>>()
    for ((key, raw) in preferences) {
        if (!key.startsWith("completed_at:")) continue
        val word = key.removePrefix("completed_at:")
        if (word !in enrolledWords) continue
        val millis = (raw as? Long)?.takeIf { it > 0 } ?: continue
        val instant = Instant.ofEpochMilli(millis)
        if (instant > now) continue
        val date = instant.atZone(zone).toLocalDate()
        rows.getOrPut(date) { mutableSetOf() }.add("core360:$word")
    }
    return rows
}

/** Source event and course preference use exactly the same item ID and canonical learning day. */
internal fun List<OverviewDay>.withCore360CompletionEvidence(ids: Map<LocalDate, Set<String>>): List<OverviewDay> =
    map { row ->
        row.copy(vocabularyIds = row.vocabularyIds + ids[LocalDate.parse(row.date)].orEmpty())
    }

internal fun readCore360CompletionEvidence(context: Context): Map<LocalDate, Set<String>> =
    core360CompletionIdsByDate(
        context.getSharedPreferences("core360_sentence_lesson", Context.MODE_PRIVATE).all,
        core360Roster().toSet(),
    )
