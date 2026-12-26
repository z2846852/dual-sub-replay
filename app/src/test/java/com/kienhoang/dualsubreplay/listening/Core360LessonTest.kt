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

    @Test fun continuePointMovesPastCurrentAndReturnsToEarlierUnfinishedWords() {
        val roster = core360Roster()
        assertEquals(roster[54], core360NextPending(roster, 53) { it in roster.take(54) })
        assertEquals(roster[2], core360NextPending(roster, 359) { it != roster[2] })
        assertNull(core360NextPending(roster, 359) { true })
        assertNull(core360NextPending(roster, 359) { it != roster[359] })
    }

    @Test fun longPressLocatesExactWordNotTheWholeDefinition() {
        val sentence = "To make someone’s work easier."
        assertEquals("someone’s", drillWordAt(sentence, sentence.indexOf("someone") + 5))
        assertEquals("work", drillWordAt(sentence, sentence.indexOf("work")))
        assertNull(drillWordAt(sentence, 2))
        assertNull(drillWordAt(sentence, sentence.lastIndex))
    }

    @Test fun builtInWordsAreReviewCardsEvenWithoutDownloadedDictionary() {
        val cards = dictionaryStudyCards(CORE_360_GOAL, DictionarySnapshot.Empty, LtwfOriginal.Empty)
        assertEquals(36, cards.size)
        val help = cards.single { it.word == "help" }
        assertEquals("core360:help", help.id)
        assertEquals(coreStarterLines.single { it.word == "help" }.meaning, help.meaning)
        assertNull(help.previousId)
    }

    @Test fun fixedRosterKeepsAll360PositionsEvenWithoutDictionary() {
        val roster = core360Roster()
        assertEquals(360, roster.size)
        assertEquals(360, roster.distinct().size)
        assertEquals(coreStarterLines.map { it.word }, roster.take(36))
        assertEquals(36, core360Lines(DictionarySnapshot.Empty).size)
    }

    @Test fun gridStatusDistinguishesNewWrongFirstPassAndCorrection() {
        val q = checkNotNull(dictionaryDrillQuestion(DictionarySnapshot.Empty, "help", "To make things easier.", null))
        val fresh = WordDrillState()
        val matched = fresh.input(q, "help")
        val wrong = matched.choose(q, q.options.first { it != q.meaning })
        assertEquals(Core360Status.NEW, core360Status(fresh))
        assertEquals(Core360Status.NEW, core360Status(matched))
        assertEquals(Core360Status.RED, core360Status(wrong))
        assertEquals(Core360Status.RED, core360Status(matched.copy(revealed = true)))
        assertEquals(Core360Status.GREEN, core360Status(matched.choose(q, q.meaning)))
        assertEquals(Core360Status.YELLOW, core360Status(wrong.choose(q, q.meaning)))
        assertEquals(Core360Status.NEW, core360Status(wrong.resetChoices()))
        assertEquals(Core360Status.GREEN, core360Status(null, legacyPassed = true))
    }

    @Test fun dictionaryRefreshDoesNotChangeSavedQuestionOptionsOrOrder() {
        val q = WordListeningQuestion("help", "Right meaning", "Help me.", listOf("Wrong", "Right meaning", "Other", "Last"))
        val attempt = WordDrillAttempt("help", WordDrillState().input(q, "help").choose(q, q.meaning))
        val raw = attempt.encode(q)
        assertEquals(q, WordDrillAttempt.restoreQuestion(raw, "help"))
        assertEquals(attempt, WordDrillAttempt.decode(raw, q))
        assertNull(WordDrillAttempt.restoreQuestion(raw, "hear"))
    }

    @Test fun priorAnswerRestoresBothChecksAndWrongChoices() {
        val q = checkNotNull(dictionaryDrillQuestion(DictionarySnapshot.Empty, "help", "To make things easier.", null))
        val wrong = q.options.first { it != q.meaning }
        val state = WordDrillState().input(q, " Help. ").choose(q, wrong).choose(q, q.meaning)
        val saved = WordDrillAttempt(" Help. ", state)
        val restored = WordDrillAttempt.decode(saved.encode(), q)
        assertEquals(saved, restored)
        assertTrue(restored.state.recalled)
        assertEquals(q.meaning, restored.state.selected)
        assertEquals(1, restored.state.correctCount)
        assertEquals(1, restored.state.wrongCount)
    }

    @Test fun resetChoicesKeepsSpellingAndClearsAccidentalChoices() {
        val q = checkNotNull(dictionaryDrillQuestion(DictionarySnapshot.Empty, "help", "To make things easier.", null))
        val wrong = q.options.first { it != q.meaning }
        val before = WordDrillState().input(q, "help").choose(q, wrong)
        assertEquals(before, before.choose(q, wrong))
        val reset = before.resetChoices()
        assertTrue(reset.recalled)
        assertTrue(reset.canChoose)
        assertEquals(0, reset.correctCount)
        assertEquals(0, reset.wrongCount)
        assertTrue(reset.choose(q, q.meaning).passed)
        assertEquals(WordDrillState(), WordDrillState(revealed = true).resetChoices())
    }

    @Test fun missingOrCorruptHistoryDoesNotFabricateAnswer() {
        val q = checkNotNull(dictionaryDrillQuestion(DictionarySnapshot.Empty, "help", "To make things easier.", null))
        assertEquals(WordDrillAttempt(), WordDrillAttempt.decode(null, q))
        assertEquals(WordDrillAttempt(), WordDrillAttempt.decode("broken", q))
    }

    @Test fun followAlongCountsAsActivityNotAsReview() {
        val event=org.json.JSONObject().put("id","test-id").put("type","core360_follow")
            .put("item_id","core360:leave").put("created_at","2026-12-06T10:00:00+08:00")
        val row=OverviewStats.daily(listOf(event),java.time.LocalDate.of(2026,12,6),1).single()
        assertEquals(setOf("core360:leave"),row.vocabularyIds)
        assertTrue(row.reviewActivityIds.isEmpty())
    }
}
