package com.kienhoang.dualsubreplay.listening

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PhoneAlignmentTest {
    @Test fun identicalTranscriptDoesNotHideSpecificSegmentFeedback() {
        val text = "I have another question about the price."
        val evidence = "another 中间近 l，question 起音近 kr，price 的元音近 ei，初听在 price 和 place 间犹豫。整句节奏较顺。"
        val result = JSONObject().put("status", "yellow").put("evidence", evidence).put("heard_text", text)
        val take = JSONObject().put("result", result)
        assertEquals("=======", take.sentenceMarks(text))
        assertEquals("==~~==~", take.wordSignals(text).display())
        assertEquals(emptySet<Int>(), evidenceCues("Work and work.", "work 尾音偏弱"))
        assertEquals(emptySet<Int>(), evidenceCues("A short word.", "short 很清楚，word 尾音完整"))
        result.put("withdrawn", true)
        assertEquals("", take.wordSignals(text).display())
    }

    @Test fun boundariesUseDictionaryVariantsAndRetainUnmatchedPhones() {
        val refs = listOf(listOf("/ɹɛd/", "/ɹid/"), listOf("/maɪ/"), listOf("/bʊk/"))
        val hints = alignPhones(refs, "ɹid maɪ bæk")
        assertEquals(listOf('=', '=', '+'), hints.map { it.mark })
        assertEquals("rid", hints.first().reference)
        assertEquals("bæk", hints.last().observed)
        val unknown = alignPhones(listOf(listOf("aɪ"), emptyList(), listOf("goʊ")), "aɪxyzɡoʊ")
        assertEquals(listOf('=', '.', '='), unknown.map { it.mark })
        assertEquals("aɪxyzgoʊ", unknown.joinToString("") { it.observed })
        assertTrue(alignPhones(refs, "").isEmpty())
        assertTrue(alignPhones(refs, "a".repeat(600)).isEmpty())
    }

    @Test fun localAndVerifiedEvidenceRemainIndependentInEitherDirection() {
        val text = "see my ship"
        val refs = mapOf("see" to "/si/", "my" to "/maɪ/", "ship" to "/ʃɪp/")
        val report = phoneReport(text, listOf("s", "i", "b", "ʃ", "ɪ", "p"), refs::get).put("hash", "abc")
        val take = JSONObject().put("audio_sha256", "abc").put("local_phones", report)
        assertEquals("L?L", take.wordSignals(text).display())
        assertFalse(take.has("result"))
        val review = JSONObject().put("status", "yellow").put("evidence", "verified")
            .put("review_detail", JSONObject().put("marks", "==!"))
        take.put("result", review)
        assertEquals("*D!", take.wordSignals(text).display())
        assertEquals("=?", report.getString("marks").take(2))
        take.put("audio_sha256", "other")
        assertEquals("==!", take.wordSignals(text).display())
    }
}
