package com.kienhoang.dualsubreplay.listening

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class Core360CompletionEvidenceTest {
    @Test fun existingPreferenceCompletionIsCreditedOnceEvenBeforeOutboxCommit() {
        val now = Instant.parse("2026-12-27T00:00:01Z")
        val completion = Instant.parse("2026-12-26T15:59:59Z").toEpochMilli()
        val wrongDateFuture = now.plusSeconds(100).toEpochMilli()
        val zone = ZoneId.of("Asia/Shanghai")
        val date = LocalDate.of(2026, 12, 26)
        val ids = core360CompletionIdsByDate(mapOf(
            "completed_at:run" to completion,
            "completed_at:unknown" to completion,
            "completed_at:walk" to wrongDateFuture,
            "completed_at:jump" to "not a timestamp",
            "resume_cursor_v2" to "walk",
        ), setOf("run", "walk", "jump"), now, zone)
        assertEquals(mapOf(date to setOf("core360:run")), ids)
        val row = OverviewDay(date.toString(), emptySet(), 0, 0, emptySet(), emptySet(), 0)
        assertEquals(setOf("core360:run"), listOf(row).withCore360CompletionEvidence(ids).single().vocabularyIds)
        val withEvent = row.copy(vocabularyIds = setOf("core360:run"))
        assertEquals(withEvent, listOf(withEvent).withCore360CompletionEvidence(ids).single())
        assertEquals(1, DailyPracticeProgress.from(listOf(row).withCore360CompletionEvidence(ids), date).todayPracticeCount)
    }
}
