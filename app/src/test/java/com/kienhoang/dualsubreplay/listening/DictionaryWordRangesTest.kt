package com.kienhoang.dualsubreplay.listening

import org.junit.Assert.assertEquals
import org.junit.Test

class DictionaryWordRangesTest {
    @Test
    fun punctuationAndHyphenatedWordsAreLinkedWithoutRegex() {
        val text = "Don't re-enter, it’s OK. — 中文; -word foo--bar."
        assertEquals(
            listOf("Don't", "re-enter", "it’s", "OK", "word", "foo", "bar"),
            dictionaryWordRanges(text).map { text.substring(it) },
        )
    }

    @Test
    fun emptyAndNonEnglishTextAreSafe() {
        assertEquals(emptyList<IntRange>(), dictionaryWordRanges(""))
        assertEquals(emptyList<IntRange>(), dictionaryWordRanges("中文 123 ---"))
    }
}
