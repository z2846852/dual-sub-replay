package com.kienhoang.dualsubreplay.listening

import org.junit.Assert.*
import org.junit.Test

class DictionaryWorkspaceTest {
    @Test fun tabsAreIndependentAndRepeatable() {
        var state = WordTabs()
        repeat(12) { state = state.open(WordTab(it.toString(), "same", "same", scroll = it)) }
        assertEquals(12, state.tabs.size)
        state = state.select("3")
        state = state.close(setOf("7"))
        assertEquals("3", state.activeId)
        assertEquals(11, state.tabs.size)
        assertEquals(3, state.active?.scroll)
        assertTrue(state.tabs.any { it.id == "11" })
        assertEquals(setOf("0","1"), state.targets("2","left"))
        assertFalse("2" in state.targets("2","others"))
        state = state.close(state.targets("2","others"), "2")
        assertEquals("2", state.activeId)
        assertEquals(1, state.tabs.size)
        assertNull(state.close(setOf("2")).active)
    }
    @Test
    fun openedCaptionWordReusesExistingTabWithoutLosingItsPosition() {
        val old =
            WordTabs()
                .open(WordTab("figure", "figure", "figure", scroll = 12))
                .open(WordTab("second", "second", "second"))
        val opened = old.openExternalWord(WordTab("fresh", "figure", "figure"))
        assertEquals(2, opened.tabs.size)
        assertEquals("figure", opened.activeId)
        assertEquals(12, opened.active?.scroll)
        assertEquals(3, opened.openExternalWord(WordTab("new", "grow", "grow")).tabs.size)
    }

    @Test fun goalOrderingRetainsNewGoalsAndRemovesMissingIds() {
        assertEquals(listOf("b","a","c"), orderedDictionaryGoals(listOf("b","obsolete"), listOf("a","b","c")))
        assertEquals(listOf("a","c","b"), moveDictionaryGoal(listOf("a","b","c"), "b", 1))
        assertEquals(listOf("a","b"), moveDictionaryGoal(listOf("a","b"), "a", -1))
    }
    @Test fun gitBlobIntegrityUsesExactUtf8Bytes() {
        assertEquals("e69de29bb2d1d6434b8b29ae775ad8c2e48c5391", dictionaryBlobSha(""))
        assertNotEquals(dictionaryBlobSha("word"), dictionaryBlobSha("word\n"))
    }
}
