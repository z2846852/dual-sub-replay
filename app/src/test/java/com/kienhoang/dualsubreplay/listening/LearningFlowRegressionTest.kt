package com.kienhoang.dualsubreplay.listening

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LearningFlowRegressionTest {
    @Test fun aiWeakPhraseFindsFullTokenSequenceNotCoincidentalWord() {
        val pack = ListeningPack("p", "Test", "A2", listOf(
            ListeningLine("exact", "A", "You should have called", ""),
            ListeningLine("notAdjacent", "A", "You should really have called", ""),
            ListeningLine("notWord", "A", "Should haveanother", "")))
        val findings = JSONArray().put(JSONObject().put("type", "weak_read").put("expected", "should have"))
        val item = WeaknessIndex.build(emptyList(), listOf(pack), findings).items.single()
        assertTrue(item.suggested)
        assertEquals(listOf("exact"), item.examples.map { it.line.id })
        assertTrue(AdaptivePlanner.weaknessTasks(item).any { it.mode == "context_listen" })
    }

    @Test fun comprehensionNeverRepeatsTheSameAnswerInTheSameQueue() {
        val reading = PracticalReading("p", "Title", "Daily", "He goes home.", "Where?",
            listOf("Home", "Office"), 0, "Home", emptyList())
        val snapshot = PracticalSnapshot(PracticalContent(emptyList(),
            listOf(reading, reading.copy(id = "p2")), emptyList()), emptyList(), emptyList(),
            emptyList(), emptyMap(), 0, emptyList())
        val tasks = AdaptivePlanner.queue(snapshot, WeaknessLibrary(emptyList(), emptyList(), 0), 5)
        assertEquals(1, tasks.size)
        assertEquals("meaning_listening", tasks.single().mode)
        assertFalse(tasks.single().seenBefore)
    }

    @Test fun restoresSeasonFromStablePartId() {
        assertEquals(4, seasonForListeningPart("2bg-s04e12-p02"))
        assertEquals(6, seasonForListeningPart("2bg-s06e01-p01"))
        assertNull(seasonForListeningPart("2bg-s99e01-p01"))
        assertNull(seasonForListeningPart("ordinary"))
    }
}
