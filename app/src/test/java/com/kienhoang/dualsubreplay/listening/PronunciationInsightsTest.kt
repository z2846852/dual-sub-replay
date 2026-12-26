package com.kienhoang.dualsubreplay.listening

import java.time.Instant
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PronunciationInsightsTest {
    private fun row(status: String, ref: Boolean = false) = JSONObject()
        .put("reference_played", ref).put("created_at", "2026-01-01T16:00:00Z")
        .put("result", JSONObject().put("status", status).put("score", 80).put("evidence", "test"))
    private fun word(id: Int, vararg rows: JSONObject) = JSONObject().put("word_id", id)
        .put("attempts", JSONArray(rows.toList()))

    @Test fun onlyIndependentPassClearsMiss() {
        val miss = row("red")
        val w = word(1, miss, row("assisted", true))
        assertSame(miss, w.currentWeakness()?.attempt)
        assertTrue(w.needsIndependentPractice())
        w.getJSONArray("attempts").put(row("green"))
        assertNull(w.currentWeakness())
        assertFalse(w.needsIndependentPractice())
    }

    @Test fun rejectUnverifiedAndSeparateAssisted() {
        val w = word(2)
        for (flag in listOf("withdrawn", "provisional")) {
            val a = row("red")
            a.getJSONObject("result").put(flag, true)
            assertNull(w.voiceSample(a))
        }
        assertNull(w.voiceSample(row("red").put("withheld", true)))
        assertNull(w.voiceSample(row("uncertain")))
        assertTrue(requireNotNull(w.voiceSample(row("yellow", true))).assisted)
        val a = row("green")
        val samples = listOf(requireNotNull(w.voiceSample(a)))
        assertEquals("2026-01-02", voiceTrend(samples, ZoneId.of("Asia/Shanghai")).keys.single().toString())
        a.getJSONObject("result").remove("score")
        assertTrue(voiceTrend(listOf(requireNotNull(w.voiceSample(a))), ZoneId.of("UTC")).isEmpty())
    }

    @Test fun prioritizeDueMissExcludeRecentPendingAndAssistedUntilDue() {
        val words = listOf(word(1), word(2,row("assisted",true)), word(3,row("red")),
            word(4,row("yellow")), word(5,JSONObject()), word(6,row("green")))
        val now = Instant.parse("2026-01-04T16:00:00Z").toEpochMilli()
        assertEquals(listOf(1), trainingSet(words, now-1) { false })
        assertEquals(listOf(3,2,1), trainingSet(words, now) { it == 4 })
        assertEquals(8, trainingSet((1..20).map { word(it) }, now) { false }.size)
    }
}
