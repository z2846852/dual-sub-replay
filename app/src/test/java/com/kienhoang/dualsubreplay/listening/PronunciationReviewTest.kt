package com.kienhoang.dualsubreplay.listening

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PronunciationReviewTest {
    @Test fun alignmentKeepsOffsetsAfterMissingExtraOrRepeatedWords() {
        assertEquals("==!=", alignedReadingMarks("I know this word.", "I know that word"))
        assertEquals("=?==", alignedReadingMarks("I can see it", "I see it"))
        assertEquals("===", alignedReadingMarks("I see it", "I can see it"))
        assertEquals("====", alignedReadingMarks("It's a big, big!", "it’s a big big"))
        assertEquals("", alignedReadingMarks("I see it", ""))
        assertEquals("", alignedReadingMarks("a ".repeat(400), "a"))
    }

    private fun attempt() = JSONObject().put("attempt_id", "t").put("batch_id", "b")
        .put("practice_mode", "shadow").put("reference_played", false).put("recent_reference", true)
        .put("result", JSONObject().put("status", "yellow").put("evidence", "verified")
            .put("heard_text", "we like it").put("score", 71).put("error_tags", JSONArray().put("final_consonant")))

    @Test fun planningShadowingAndOldPlaybackDoNotProveTheModelActuallyPlayed() {
        val a = attempt()
        assertFalse(a.reviewShadow())
        assertEquals(ReadingCause.PRONUNCIATION, a.suggestedCause())
        a.put("user_shadow", true).put("user_cause", "MISREAD")
        assertTrue(a.reviewShadow())
        assertFalse(a.actualShadow())
        assertEquals(ReadingCause.MISREAD, a.effectiveCause())
        a.remove("user_cause")
        assertEquals(ReadingCause.PRONUNCIATION, a.effectiveCause())
        a.getJSONObject("result").put("withdrawn", true)
        assertNull(a.suggestedCause())
        assertEquals("", a.sentenceMarks("We like it."))
    }

    @Test fun detailsRequireMatchingEvidenceAllowPhoneticCorrectionsAndKeepHumanChoices() {
        val a = attempt().put("user_cause", "SLIP")
        val target = "We like it."
        val entry = JSONObject().put("word", target).put("attempts", JSONArray().put(a))
        val bank = JSONObject().put("words", JSONArray().put(entry))
        val detail = JSONObject().put("batch_id", "b").put("attempt_id", "t").put("audio_sha256", "hash")
            .put("target", target).put("marks", "=!?").put("cause", "STRESS")
        val input = JSONObject().put("schema_version", 1).put("items", JSONArray().put(detail))
        assertEquals(0, bank.applyReadingSupplements(input, mapOf("t" to "other")))
        assertEquals("===", a.sentenceMarks(target))
        assertEquals(1, bank.applyReadingSupplements(input, mapOf("t" to "hash")))
        assertEquals(0, bank.applyReadingSupplements(input, mapOf("t" to "hash")))
        assertEquals("=!?", a.sentenceMarks(target))
        assertEquals(ReadingCause.STRESS, a.suggestedCause())
        assertEquals(ReadingCause.SLIP, a.effectiveCause())
        assertEquals(71, a.validReview()?.numericPronunciationScore())
        assertFalse(a.applyReadingDetail(target, detail.put("marks", "!")))
        assertFalse(a.applyReadingDetail(target, detail.put("marks", "xxx")))
    }

    @Test fun voiceCacheCountsOnlyRealHitsAndInterleavesMissingDistinctItems() {
        val s = VoiceInventory(linkedSetOf("a", "b", "c"), linkedSetOf("c", "d e"), setOf("a", "outside"))
        assertEquals(4, s.all.size)
        assertEquals(1, s.done)
        assertEquals(3, s.missing)
        assertEquals(listOf("b", "d e", "c"), s.queue())
        assertEquals(.25f, s.fraction, .001f)
        assertEquals(0f, VoiceInventory().fraction, .001f)
        assertTrue(s.copy(ready = s.all).queue().isEmpty())
    }

    @Test fun comparisonUsesLatestValidScoresInEachModeAndIgnoresOtherRounds() {
        fun row(score: Int, shadow: Boolean): JSONObject = attempt().put("reference_played", shadow).also {
            it.getJSONObject("result").put("score", score)
        }
        val corrected = row(94, false).put("user_shadow", true)
        val samples = JSONArray().put(row(30, false)).put(row(80, true)).put(row(57, false))
            .put(corrected).put(row(100, true).put("retest", true))
            .put(row(99, false).put("withheld", true))
            .put(row(98, true).also { it.getJSONObject("result").put("provisional", true) })
        val word = JSONObject().put("attempts", samples)
        assertEquals(ReadingComparison(57, 94), word.compareReadingModes(false))
        assertNull(word.compareReadingModes(true))
        corrected.remove("user_shadow")
        assertEquals(ReadingComparison(94, 80), word.compareReadingModes(false))
    }
}
