package com.kienhoang.dualsubreplay.listening

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DictionaryDisplayChunksTest {
    @Test
    fun longEntryIsBoundedWithoutLosingItsPunctuationOrWhitespace() {
        val source = "It's a word.\nStill the same meaning! ".repeat(230)
        val chunks = dictionaryDisplayChunks(source, 53)
        assertEquals(source, chunks.joinToString(""))
        assertTrue(chunks.all { it.length in 1..53 })
    }

    @Test
    fun doesNotSplitUnicodeSurrogatePairs() {
        val chunks = dictionaryDisplayChunks("a🌙a🌙🌙", 2)
        assertEquals("a🌙a🌙🌙", chunks.joinToString(""))
        assertFalse(chunks.any { it.first().isLowSurrogate() || it.last().isHighSurrogate() })
    }
}
