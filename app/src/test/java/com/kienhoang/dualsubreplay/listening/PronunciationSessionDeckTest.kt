package com.kienhoang.dualsubreplay.listening

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PronunciationSessionDeckTest {
    private fun item(number: Int, expression: Boolean = false, recorded: Boolean = false) =
        PronunciationOverviewRow(PronunciationPromptKey(expression, number), "fixture $number",
            if (recorded) "recorded" else "new", null, hasRecording = recorded)

    @Test fun mixedOrderSurvivesStoreUpdatesAndSameNumbersNeverAlias() {
        val word = item(1)
        val phrase = item(1, expression = true)
        val extra = item(2)
        val deck = PronunciationSessionDeck(listOf(phrase, extra, word), listenFirst = true, advanceAfterSave = false)
        val words = listOf(extra, word).associateBy { it.key }
        val expressions = listOf(phrase).associateBy { it.key }
        var opened: PronunciationPromptKey? = null
        val middle = deck.route(extra.key, words, expressions) { opened = it }!!
        assertEquals(phrase.key, middle.previous)
        assertEquals(word.key, middle.next)
        assertEquals("本轮 2/3", middle.positionLabel)
        assertTrue(middle.listenFirst == true)
        assertFalse(middle.advanceAfterSave)
        middle.open(middle.previous!!)
        assertEquals(phrase.key, opened)
        assertNull(deck.route(word.key, words, expressions) {}!!.next)
    }

    @Test fun jumpUsesLiveStatusAndSkipsNewlyArchivedItemsWithoutResorting() {
        val first = item(1)
        val second = item(2)
        val third = item(3)
        val last = item(4)
        val deck = PronunciationSessionDeck(listOf(first, second, third, last), false, true)
        val changed = listOf(first, item(2, recorded = true), third.copy(membership = "已放弃"), last)
        val nav = deck.route(first.key, changed.associateBy { it.key }, null) {}!!
        assertEquals(second.key, nav.next)
        assertEquals(last.key, nav.nextUnrecorded)
        assertEquals(last.key, nav.nextPractice)
        assertEquals("本轮 1/3", nav.positionLabel)
    }

    @Test fun archivedRoundAndFirstLoadAreStillUsableWithoutAddingOtherRows() {
        val absent = item(6)
        val archived = item(8).copy(membership = "已完成")
        val deck = PronunciationSessionDeck(listOf(archived, absent), null, true)
        assertEquals(absent.key, deck.route(archived.key, null, null) {}!!.next)
        val loaded = listOf(archived, item(9)).associateBy { it.key }
        assertNull(deck.route(archived.key, loaded, null) {}!!.next)
        assertNull(deck.route(item(9).key, loaded, null) {})
    }
}
