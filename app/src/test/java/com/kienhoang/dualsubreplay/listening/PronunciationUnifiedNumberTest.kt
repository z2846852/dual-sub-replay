package com.kienhoang.dualsubreplay.listening

import org.junit.Assert.*
import org.junit.Test

class PronunciationUnifiedNumberTest {
    @Test fun identicalStorageNumbersInTwoCatalogsAreDistinctVisibleItems() {
        val word = PronunciationPromptKey(false, 23)
        val expression = PronunciationPromptKey(true, 23)
        assertEquals("23", word.label)
        assertEquals("E23", expression.label)
        assertNotEquals(word, expression)
        assertEquals(2, setOf(word.label, expression.label).size)
    }

    @Test fun existingStorageNumbersAreNotReassigned() {
        assertEquals("1", PronunciationPromptKey(false, 1).label)
        assertEquals("362", PronunciationPromptKey(false, 362).label)
        assertEquals("E50", PronunciationPromptKey(true, 50).label)
        assertEquals(50, expressionNumber("E000050"))
    }
}
