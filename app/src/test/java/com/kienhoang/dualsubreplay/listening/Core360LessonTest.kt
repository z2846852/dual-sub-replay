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

    @Test fun matchingInputUnlocksFourChoicesWithoutAdvancing() {
        val q = checkNotNull(dictionaryDrillQuestion(DictionarySnapshot.Empty, "help", "To make things easier.", null))
        val untouched = WordDrillState()
        assertEquals(untouched, untouched.choose(q, q.meaning))
        assertEquals(untouched, untouched.input(q, "he"))
        val matched = untouched.input(q, "  Help.  ")
        assertTrue(matched.recalled)
        assertTrue(matched.canChoose)
        assertFalse(matched.advanceAutomatically)
        assertFalse(matched.canAdvance)
        val correct = matched.choose(q, q.meaning)
        assertTrue(correct.advanceAutomatically)
        assertTrue(correct.passed)
        assertEquals(correct, correct.choose(q, q.options.first { it != q.meaning }))
    }

    @Test fun wrongMeaningWaitsAndRevealNeverAutoAdvances() {
        val q = checkNotNull(dictionaryDrillQuestion(DictionarySnapshot.Empty, "help", "To make things easier.", null))
        val matched = WordDrillState().input(q, "help")
        val distractor = q.options.first { it != q.meaning }
        val wrong = matched.choose(q, distractor)
        assertFalse(wrong.advanceAutomatically)
        assertTrue(wrong.canChoose)
        assertTrue(wrong.choose(q, q.meaning).advanceAutomatically)
        assertFalse(wrong.choose(q, q.meaning).passed)
        val revealed = matched.copy(revealed = true)
        assertTrue(revealed.canAdvance)
        assertFalse(revealed.advanceAutomatically)
        assertEquals(revealed, revealed.choose(q, q.meaning))
    }

    @Test fun acceptsCapitalizationPunctuationAndWholeKeywordButNotSubstringsOrHomophones() {
        assertTrue(wordDrillMatch("help", " Help. "))
        assertTrue(wordDrillMatch("help", "h, e.l p"))
        assertTrue(wordDrillMatch("help", "Please, help me."))
        assertTrue(wordDrillMatch("don't", "DON’T"))
        assertTrue(wordDrillMatch("don't", "Please, don’t go."))
        assertFalse(wordDrillMatch("help", "helping"))
        assertFalse(wordDrillMatch("help", "unhelpful"))
        assertFalse(wordDrillMatch("know", "no"))
        assertFalse(wordDrillMatch("hear", "here"))
        assertFalse(wordDrillMatch("help", " . ,  "))
    }

    @Test fun followAlongCountsAsActivityNotAsReview() {
        val event=org.json.JSONObject().put("id","test-id").put("type","core360_follow")
            .put("item_id","core360:leave").put("created_at","2026-12-06T10:00:00+08:00")
        val row=OverviewStats.daily(listOf(event),java.time.LocalDate.of(2026,12,6),1).single()
        assertEquals(setOf("core360:leave"),row.vocabularyIds)
        assertTrue(row.reviewActivityIds.isEmpty())
    }
}
