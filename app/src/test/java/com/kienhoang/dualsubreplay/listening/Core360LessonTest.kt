package com.kienhoang.dualsubreplay.listening

import org.junit.Assert.*
import org.junit.Test

class Core360LessonTest {
    @Test fun offlineStarterHasFixedSentencesAndThreeLessons() {
        val rows=core360Lines(DictionarySnapshot.Empty)
        assertEquals(36,rows.size)
        assertEquals(36,rows.map { it.word }.distinct().size)
        assertTrue(rows.all { !it.sentence.isNullOrBlank() && it.meaning.isNotBlank() })
        assertEquals("I have to leave now.",rows.first().sentence)
        assertEquals(6,coreLessonResume(rows,"ask",emptySet()))
        assertEquals(1,coreLessonResume(rows,"unavailable",setOf("leave")))
    }

    @Test fun followAlongCountsAsActivityNotAsReview() {
        val event=org.json.JSONObject().put("id","test-id").put("type","core360_follow")
            .put("item_id","core360:leave").put("created_at","2026-12-06T10:00:00+08:00")
        val row=OverviewStats.daily(listOf(event),java.time.LocalDate.of(2026,12,6),1).single()
        assertEquals(setOf("core360:leave"),row.vocabularyIds)
        assertTrue(row.reviewActivityIds.isEmpty())
    }
}
