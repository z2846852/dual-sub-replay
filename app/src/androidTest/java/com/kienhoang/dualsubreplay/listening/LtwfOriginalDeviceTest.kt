package com.kienhoang.dualsubreplay.listening

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Exercise the real Android ICU engine, not just desktop JVM regex. */
class LtwfOriginalDeviceTest {
    @Test fun originalDictionaryInitializesAndParsesMarkedWordsOnAndroid() {
        assertTrue(isOriginalLtwfGoal(LTWF_COURSE))
        val data = parseLtwfOriginal(
            "1-01. {sample}, {samples}. [First test.]\nNext test.\n# comment\n2-01. {other_word}. [Other text.]",
            "# INDEX: sample = A sample meaning.\n# INDEX: other_word, second_word = Another meaning.",
            strict = false,
        )
        assertEquals(listOf("sample", "other word"), data.lessons.map { it.title })
        assertEquals(listOf("sample", "samples"), data.lessons.first().aliases)
        assertTrue(data.lessons.first().text.contains("Next test."))
        assertFalse(data.lessons.first().text.contains("comment"))
        assertEquals(listOf("ltwf-l-1-01", "ltwf-i-0"), data.lookup("sample", LTWF_COURSE).map { it.id })
        assertEquals("other word", data.lookup("second word", LTWF_INDEX).first().title)
    }
}
