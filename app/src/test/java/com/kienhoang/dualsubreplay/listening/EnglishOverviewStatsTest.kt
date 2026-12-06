package com.kienhoang.dualsubreplay.listening

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class EnglishOverviewStatsTest {
    private fun check(id: String, at: String, line: String, attempt: Int = 1,
        hint: Int = 0, passed: Boolean = true, typo: Boolean = false): JSONObject =
        JSONObject().put("id", id).put("type", "recall_checked").put("created_at", at)
            .put("dialogue_id", "p").put("line_id", line).put("attempt", attempt)
            .put("hint_level", hint).put("passed", passed)
            .put("review_label", if (typo) "typo" else "")

    @Test fun countsUniqueSentencesAndIndependentSamplesWithoutInventingEmptyDays() {
        val date = "2026-12-01T12:00:00+08:00"
        val rows = listOf(
            check("a", date, "1", passed = false),
            check("b", date, "1", attempt = 2),
            check("c", date, "2", hint = 1),
            check("d", date, "3"),
            check("d", date, "3"),
            check("e", date, "4", typo = true),
        )
        val days = OverviewStats.daily(rows, LocalDate.parse("2026-12-01"), 2)
        assertNull(days.first().accuracy)
        assertEquals(3, days.last().practicedIds.size)
        assertEquals(2, days.last().independentChecks)
        assertEquals(1, days.last().independentPasses)
        assertEquals(50, days.last().accuracy)
    }

    @Test fun yearCalendarRetainsOlderActivityAndCountsFourCategories() {
        val date = "2026-04-01T16:00:00Z"
        fun event(id: String, type: String) = JSONObject().put("id", id).put("type", type)
            .put("created_at", date).put("line_id", "1").put("knowledge_id", "k")
        val rows = listOf(check("a", date, "1"), check("b", date, "1", attempt = 2),
            event("w", "knowledge_review"), event("w2", "knowledge_review"),
            event("r", "recall_retention"), event("n", "raw_note"), event("n", "raw_note"),
            event("old", "raw_note").put("deleted", true))
        val year = OverviewStats.daily(rows, LocalDate.parse("2026-12-01"), 366)
        assertEquals(366, year.size)
        assertEquals(listOf(0, 1, 3, 0), year.single { it.date == "2026-04-02" }.calendarCounts())
        assertEquals(listOf(0, 0, 0, 0), year.last().calendarCounts())
        assertEquals(true, year.takeLast(30).all { it.calendarCounts().sum() == 0 })
    }

    @Test fun calendarSeparatesVocabularyReviewAndRealEnglishVideoTime() {
        val date = "2026-12-01T12:00:00+08:00"
        fun vocab(id: String, mode: String) = JSONObject().put("id", id).put("type", "practical_review")
            .put("created_at", date).put("skill", "vocabulary").put("item_id", "word")
            .put("grade", 3).put("study_mode", mode)
        val day = LocalDate.parse("2026-12-01")
        val rows = listOf(vocab("a","learn"), vocab("b","learn"), vocab("c","review"),
            vocab("d","learn").put("source","dictionary-study-baseline"), check("e",date,"1"))
        val video = listOf(com.kienhoang.dualsubreplay.data.ImmersionDay(day,"en",90_000,1),
            com.kienhoang.dualsubreplay.data.ImmersionDay(day,"zh",900_000,1))
        val result = OverviewStats.daily(rows, day, 1).withVideoActivity(video).single()
        assertEquals(listOf(1,1,1,2), result.calendarCounts())
        assertEquals(90_000L, result.videoMs)
    }
    @Test fun groupsEventsByBeijingCalendarDay() {
        assertEquals("2026-12-02", OverviewStats.dateOf("2026-12-01T16:00:00Z"))
        assertNull(OverviewStats.dateOf("invalid"))
    }
}
