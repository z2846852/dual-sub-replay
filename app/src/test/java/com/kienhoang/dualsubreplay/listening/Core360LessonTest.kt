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
        assertEquals(5,coreLessonResume(rows,"ask",emptySet()))
        assertEquals(1,coreLessonResume(rows,"unavailable",setOf("leave")))
    }

    @Test fun offlineQuestionsHaveExactlyFourDistinctEnglishChoices() {
        for (line in core360Lines(DictionarySnapshot.Empty)) {
            val question = checkNotNull(dictionaryDrillQuestion(DictionarySnapshot.Empty, line.word, line.meaning, line.sentence))
            assertEquals(4, question.options.distinct().size)
            assertEquals(1, question.options.count { it == question.meaning })
            assertEquals(line.sentence, question.sentence)
        }
    }

    @Test fun checkRequiresListeningAndRecallBeforeMeaningAndDoesNotRewardRevealOrRetry() {
        val question = checkNotNull(dictionaryDrillQuestion(DictionarySnapshot.Empty, "help", "To make things easier.", null))
        val untouched = WordDrillState()
        assertEquals(untouched, untouched.choose(question, question.meaning))
        assertFalse(untouched.canAdvance)
        val listened = untouched.copy(listened = true)
        assertFalse(listened.canChoose)
        val recalled = listened.copy(recalled = true)
        val correct = recalled.choose(question, question.meaning)
        assertTrue(correct.canAdvance)
        assertTrue(correct.passed)
        val distractor = question.options.first { it != question.meaning }
        val retried = recalled.choose(question, distractor)
        assertFalse(retried.canAdvance)
        assertFalse(retried.choose(question, question.meaning).passed)
        assertTrue(recalled.copy(revealed = true).canAdvance)
        assertFalse(recalled.copy(revealed = true).choose(question, question.meaning).passed)
    }

    @Test fun speechCheckMatchesWordRatherThanSubstringOrEntireUnrelatedPhrase() {
        assertTrue(wordDrillMatch("help", " Help! "))
        assertTrue(wordDrillMatch("don't", "don’t"))
        assertFalse(wordDrillMatch("help", "helping"))
        assertFalse(wordDrillMatch("help", "help me"))
        assertFalse(wordDrillMatch("help", ""))
    }

    @Test fun followAlongCountsAsActivityNotAsReview() {
        val event=org.json.JSONObject().put("id","test-id").put("type","core360_follow")
            .put("item_id","core360:leave").put("created_at","2026-12-06T10:00:00+08:00")
        val row=OverviewStats.daily(listOf(event),java.time.LocalDate.of(2026,12,6),1).single()
        assertEquals(setOf("core360:leave"),row.vocabularyIds)
        assertTrue(row.reviewActivityIds.isEmpty())
    }
}
