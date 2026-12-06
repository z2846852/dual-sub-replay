package com.kienhoang.dualsubreplay.listening

import org.junit.Assert.*
import org.junit.Test

class DictionaryStudyTest {
    private val cards = listOf("a", "b", "c").map { DictionaryStudyCard(it, it, "definition", emptyList()) }

    @Test fun onlyRatedDueCardsEnterReviewInDueOrder() {
        val now = 1000000L
        fun mem(due: Long) = Fsrs6.Memory(5.0, 1.0, 0, due, 1)
        val memories = mapOf("a" to mem(now - 1), "b" to mem(now - 100), "c" to mem(now + 1))
        assertEquals(listOf("b", "a"), dictionaryDueCards(cards, memories, now).map { it.id })
        assertEquals(emptyList<DictionaryStudyCard>(), dictionaryDueCards(cards, emptyMap(), now))
    }

    @Test fun resumeUsesStableIdAndFallsBackToUnrated() {
        val mem = Fsrs6.Memory(5.0, 1.0, 0, 1, 1)
        assertEquals(2, dictionaryResumeIndex(cards, "c", emptyMap()))
        assertEquals(1, dictionaryResumeIndex(cards, "removed", mapOf("a" to mem)))
        assertEquals(0, dictionaryResumeIndex(emptyList(), "", emptyMap()))
    }

    @Test fun originalGroupsMatchSourceBoundaries() {
        assertEquals("1A", ltwfGroupForRecord("original:ltwf-l-1-01"))
        assertEquals("1A", ltwfGroupForRecord("original:ltwf-l-1-04"))
        assertEquals("1B", ltwfGroupForRecord("original:ltwf-l-1-05"))
        assertEquals("7C", ltwfGroupForRecord("original:ltwf-l-7-13"))
        assertEquals("12H", ltwfGroupForRecord("original:ltwf-l-12-31"))
        assertNull(ltwfGroupForRecord("original:ltwf-l-1-32"))
        assertNull(ltwfGroupForRecord("original:ltwf-i-1"))
    }

    @Test fun studyAndQuizUseSameSenseKey() {
        assertEquals("dict-" + practicalDigest("entry/sense").take(32), dictionaryStudyItemId("sense:entry/sense"))
        assertNotEquals(dictionaryStudyItemId("sense:entry/sense"), dictionaryStudyItemId("original:ltwf-l-1-01"))
    }

    @Test fun originalCoursePreservesRecordOrder() {
        val original = LtwfOriginal(listOf(
            LtwfRecord("ltwf-l-1-01", "see", listOf("see"), 1, "first"),
            LtwfRecord("ltwf-l-1-02", "think", listOf("think"), 1, "second")
        ), emptyList())
        val result = dictionaryStudyCards(LTWF_COURSE, DictionarySnapshot.Empty, original)
        assertEquals(listOf("see", "think"), result.map { it.word })
        assertEquals(listOf("original:ltwf-l-1-01", "original:ltwf-l-1-02"), result.map { it.id })
    }
}
