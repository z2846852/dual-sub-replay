package com.kienhoang.dualsubreplay.listening

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Instant
import java.time.LocalDate

class DailyPracticeProgressTest {
    private val today = LocalDate.parse("2026-12-27")
    private fun day(date: LocalDate, words: Set<String> = emptySet(), videoMs: Long = 0L) =
        OverviewDay(date.toString(), emptySet(), 0, 0, emptySet(), emptySet(), 0,
            vocabularyIds = words, videoMs = videoMs)

    @Test fun actualPracticeStreakAndGoalAreIndependent() {
        val rows = listOf(day(today.minusDays(2), setOf("core360:a")),
            day(today.minusDays(1), setOf("core360:b")), day(today, videoMs = 60_000))
        val first = DailyPracticeProgress.from(rows, today, 5)
        assertEquals(0, first.todayPracticeCount)
        assertEquals(2, first.streakDays)
        assertEquals(2, first.totalPracticeCount)
        assertFalse(first.completed)
        assertEquals(listOf(false, false, true, true, false), first.last7Days.takeLast(5).map { it.completed })
        val next = DailyPracticeProgress.from(rows, today, 1, mapOf(today to setOf("word:1")))
        assertEquals(3, next.streakDays)
        assertTrue(next.completed)
        assertFalse(DailyPracticeProgress.from(rows, today, 10,
            mapOf(today to setOf("word:1"))).completed)
    }

    @Test fun countDistinctExercisesNotRetriesOrIdenticalReadingAndListening() {
        val row = day(today, setOf("core360:a")).copy(
            practicedIds = setOf("p/1"), retestIds = setOf("p/1", "p/2"),
            reviewActivityIds = setOf("practical:passage/meaning_listening", "practical:passage/reading"))
        val actual = DailyPracticeProgress.from(listOf(row), today, 10,
            mapOf(today to setOf("word:1", "expression:E000001"), today.plusDays(1) to setOf("word:99")))
        assertEquals(6, actual.todayPracticeCount)
        assertEquals(6, actual.totalPracticeCount)
    }

    private fun attempt(id: String, at: String, sha: String = "a".repeat(64)) = JSONObject()
        .put("attempt_id", id).put("created_at", at).put("audio_sha256", sha)
    private fun bank(vararg items: JSONObject) = JSONObject().put("schema_version", 1).put("words", JSONArray(items.toList()))
    @Test fun recordingsCountByOriginalShanghaiDateEvenWhenTheDraftWasReplaced() {
        val current = "2026-12-26T16:00:00Z"
        val before = "2026-12-26T15:59:59Z"
        val exp = JSONObject().put("expression_id", "E000009")
            .put("attempts", JSONArray().put(attempt("now", current)).put(attempt("again", current))
                .put(attempt("bad", current, "bad")).put(attempt("future", "2026-12-28T00:00:00Z")))
            .put("practice_history", JSONArray().put(attempt("replaced", before)))
        val word = JSONObject().put("word_id", 9).put("attempts", JSONArray().put(attempt("word", current)))
        val ids = DailyPronunciationActivity.idsByDate(bank(word), bank(exp), Instant.parse("2026-12-27T02:00:00Z"))
        assertEquals(setOf("expression:E000009"), ids[today.minusDays(1)])
        assertEquals(setOf("expression:E000009", "word:9"), ids[today])
        assertNull(ids[today.plusDays(1)])
    }

    @get:Rule val temp = TemporaryFolder()
    @Test fun snapshotRemainsReadOnlyAndUncommittedDataIsNotRead() {
        val directory = temp.newFolder()
        val replacement = java.io.File(directory, "state.json.new")
        replacement.writeText("uncommitted")
        assertThrows(IllegalStateException::class.java) { DailyPronunciationActivity.readCommittedSnapshot(directory) }
        assertTrue(replacement.exists())
        val base = java.io.File(directory, "state.json")
        base.writeText(bank().toString())
        assertEquals(0, DailyPronunciationActivity.readCommittedSnapshot(directory).getJSONArray("words").length())
        val backup = java.io.File(directory, "state.json.bak")
        backup.writeText(bank(JSONObject().put("word_id", 1)).toString())
        base.writeText("partial")
        assertEquals(1, DailyPronunciationActivity.readCommittedSnapshot(directory).getJSONArray("words").length())
        assertTrue(backup.exists())
        assertTrue(base.readText() == "partial")
    }
}
