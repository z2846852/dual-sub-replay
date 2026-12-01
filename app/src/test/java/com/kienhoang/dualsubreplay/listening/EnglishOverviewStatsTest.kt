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

    @Test fun groupsEventsByBeijingCalendarDay() {
        assertEquals("2026-12-02", OverviewStats.dateOf("2026-12-01T16:00:00Z"))
        assertNull(OverviewStats.dateOf("invalid"))
    }
}
