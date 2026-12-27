package com.kienhoang.dualsubreplay.listening

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PronunciationNavigationTest {
    @Test fun normalNextUsesEveryVisibleIdAcrossDifferentStatuses() {
        val ids = listOf(1, 2, 3, 5, 8)
        val statuses = mapOf(1 to "new", 2 to "recorded", 3 to "pending", 5 to "red", 8 to "new")
        var current = ids.first()
        for ((index, expected) in ids.drop(1).withIndex()) {
            val move = findPronunciationGridMove(ids, current, wrap = true)
            assertEquals(PronunciationGridMove(index + 1, expected, false), move)
            assertEquals(statuses[expected], statuses[move?.wordId])
            current = expected
        }
    }

    @Test fun nextWrapsOnlyWhenRequestedAndNeverSelectsCurrent() {
        val ids = listOf(3, 8, 42)
        assertEquals(PronunciationGridMove(0, 3, true), findPronunciationGridMove(ids, 42, wrap = true))
        assertNull(findPronunciationGridMove(ids, 42, wrap = false))
        assertNull(findPronunciationGridMove(listOf(42), 42, wrap = true))
        assertNull(findPronunciationGridMove(emptyList(), 42, wrap = true))
    }

    @Test fun afterSelectionIsArchivedMoveFindsNextVisibleId() {
        val ids = listOf(3, 8, 42)
        assertEquals(PronunciationGridMove(1, 8, false), findPronunciationGridMove(ids, 7, wrap = true))
        assertEquals(PronunciationGridMove(0, 3, false), findPronunciationGridMove(ids, 0, wrap = true))
        assertEquals(PronunciationGridMove(0, 3, true), findPronunciationGridMove(ids, 75, wrap = true))
    }

    @Test fun findUnrecordedIsExplicitAndSearchesOnlyTheDisplayedGrid() {
        val ids = listOf(1, 3, 5, 7)
        val unrecorded = setOf(1, 4, 7) // 4 is hidden, 3 and 5 have audio.
        assertEquals(PronunciationGridMove(3, 7, false), findPronunciationGridMove(ids, 1, wrap = true) { it in unrecorded })
        assertEquals(PronunciationGridMove(0, 1, true), findPronunciationGridMove(ids, 7, wrap = true) { it in unrecorded })
        assertNull(findPronunciationGridMove(ids, 7, wrap = true) { it in setOf(4, 7) })
    }
    @Test fun unifiedOverviewSortAndShortcutsPreserveSeparateNamespaces() {
        val word = PronunciationPromptKey(false, 1)
        val expression = PronunciationPromptKey(true, 1)
        val next = PronunciationPromptKey(false, 2)
        val rows = listOf(
            PronunciationOverviewRow(expression, "I can make it.", "new", null),
            PronunciationOverviewRow(next, "work", "recorded", null, hasRecording = true),
            PronunciationOverviewRow(word, "driver", "new", null),
            PronunciationOverviewRow(PronunciationPromptKey(false, 3), "archived", "new", null, "已完成"),
        )
        val ordered = filterAndSortOverview(rows, "", PronunciationQueueOptions(excludeCompleted = false, excludeDeferred = false), PronunciationOverviewSort.NUMBER)
        assertEquals(listOf("1", "2", "3", "E1"), ordered.map { it.key.label })
        assertEquals(expression, nextOverviewUnrecorded(ordered, word))
        assertEquals(word, nextOverviewUnrecorded(ordered, expression))
        assertEquals(listOf(word, expression), filterAndSortOverview(rows, "", PronunciationQueueOptions(queues = setOf(PronunciationWorkQueue.NEW)),
            PronunciationOverviewSort.NUMBER).map { it.key })
        assertEquals(listOf(expression), filterAndSortOverview(rows, "e000001", PronunciationQueueOptions(excludeCompleted = false, excludeDeferred = false),
            PronunciationOverviewSort.NUMBER).map { it.key })
    }
}
