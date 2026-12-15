package com.kienhoang.dualsubreplay.listening

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PronunciationPresentationTest {
    private val batch = JSONObject().put("batch_id", "b").put("uploaded", true)
    private val root = JSONObject().put("batches", JSONArray().put(batch))

    private fun result(status: String, mode: String = "ipa_estimate") = JSONObject()
        .put("status", status)
        .put("heard", PronunciationHeard(mode, "tɛst", "a listening note", emptyList()).asJson())

    private fun word(vararg attempts: JSONObject) = JSONObject().put("attempts", JSONArray(attempts.toList()))

    @Test fun listeningNotesAreNotScoresOrUnrecordedWords() {
        val note = result("uncertain")
        val word = word(JSONObject().put("result", note))
        val before = word.toString()
        assertEquals("heard", root.practiceStage(word))
        assertEquals("uncertain", word.outcome())
        assertEquals(before, word.toString())
        assertEquals("impression", pronunciationStage("uncertain", result("uncertain", "approximate")))
        assertEquals("uncertain", pronunciationStage("uncertain", result("uncertain", "uncertain")))
        assertEquals("uncertain", pronunciationStage("uncertain", JSONObject().put("heard", JSONObject().put("ipa", "tɛst"))))
        assertEquals("review", pronunciationStage("uncertain", note.put("withdrawn", true)))
        assertEquals("review", pronunciationStage("uncertain", result("uncertain").put("provisional", true)))
        for (grade in listOf("red", "yellow", "green", "assisted")) {
            assertEquals(grade, root.practiceStage(word(JSONObject().put("result", result(grade)))))
        }
    }

    @Test fun sameWordAcrossRecordingSyncAndRerecordingDoesNotKeepAStaleColor() {
        val take = JSONObject()
        val word = word()
        assertEquals("new", root.practiceStage(word))
        word.getJSONArray("attempts").put(take)
        assertEquals("recorded", root.practiceStage(word))
        take.put("withheld", true)
        assertEquals("local", root.practiceStage(word))
        take.put("withheld", false).put("batch_id", "b")
        assertEquals("pending", root.practiceStage(word))
        take.put("result", result("uncertain"))
        assertEquals("heard", root.practiceStage(word))
        word.getJSONArray("attempts").put(JSONObject())
        assertEquals("recorded", root.practiceStage(word))
        assertTrue(word.attempts().first().has("result"))
    }

    @Test fun showsBlindReadbackJustOnceAndPreservesNewInformation() {
        val evidence = "Short vowel. " + "Distinct evidence. ".repeat(50).trim()
        val combined = "Blind: test. $evidence"
        val result = JSONObject().put("evidence", evidence).put("note", combined)
        assertEquals(combined, pronunciationFeedback(result))
        assertEquals(evidence, pronunciationFeedback(result.put("note", evidence)))
        assertEquals(evidence + "\nLonger vowel", pronunciationFeedback(result.put("note", "Longer vowel")))
        assertEquals("Longer vowel", pronunciationFeedback(result.put("evidence", "")))
        assertEquals("", pronunciationFeedback(null))
    }
}
