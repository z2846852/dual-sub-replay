package com.kienhoang.dualsubreplay.listening

import org.junit.Assert.*
import org.junit.Test

class LtwfOriginalTest {
    @Test fun numberedGroupsAndContinuationKeepOrder() {
        val data = parseLtwfOriginal("1-01. {sample}, {samples}. [First test.]\nNext test.\n# comment\n2-01. {other_word}. [Other text.]",
            "# INDEX: sample = A sample meaning.\n# INDEX: other_word, second_word = Another meaning.",strict=false)
        assertEquals(listOf("sample","other word"),data.lessons.map { it.title })
        assertTrue(data.lessons[0].text.contains("Next test."))
        assertFalse(data.lessons[0].text.contains("comment"))
        assertEquals(listOf("ltwf-l-1-01","ltwf-i-0"),data.lookup("sample",LTWF_COURSE).map { it.id })
        assertEquals("other word",data.lookup("second word",LTWF_INDEX).first().title)
    }
    @Test(expected=IllegalArgumentException::class)
    fun incompleteSourceRejected() { parseLtwfOriginal("1-01. {test}.","") }
}
