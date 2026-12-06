package com.kienhoang.dualsubreplay.listening

import org.junit.Assert.*
import org.junit.Test

class DictionaryOfflineResourcesTest {
    @Test fun preservesOriginalExampleGroups() {
        assertEquals(listOf("A sees B.", "This thing is small."), ltwfStudyExamples("{see}, {sees}. [[A {sees} B.]] [[[\"This thing is small.\"]]]").map { it.trim('"') })
    }
    @Test fun longSpeechNeverTruncates() {
        val text = (1..100).joinToString(" ") { "word" + it }
        val chunks = dictionaryAudioChunks(text)
        assertTrue(chunks.all { it.length <= 200 })
        assertEquals(text, chunks.joinToString(" "))
        assertEquals(listOf("see"), dictionaryAudioChunks(" see "))
    }
    @Test fun deduplicatesSharedAudio() {
        val cards = listOf(DictionaryStudyCard("a","see","see",listOf("see","a thing")), DictionaryStudyCard("b","thing","a thing",listOf("see")))
        assertEquals(listOf("see","a thing","a","thing"), dictionaryOfflineAudio("goal",cards,DictionarySnapshot.Empty,LtwfOriginal.Empty))
    }
}
