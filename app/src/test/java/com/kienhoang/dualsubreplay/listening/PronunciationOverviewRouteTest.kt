package com.kienhoang.dualsubreplay.listening

import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class PronunciationOverviewRouteTest {
    @Test fun shuffleStartsAtTappedPromptAndContainsOnlyDisplayedRowsOnce() {
        val displayed = listOf("1", "7", "E1", "E12")
        for (seed in 0..30) {
            for (tapped in displayed) {
                val order = overviewSessionOrder(displayed, true, tapped, Random(seed))
                assertEquals(tapped, order.first())
                assertEquals(displayed.size, order.size)
                assertEquals(displayed.toSet(), order.toSet())
            }
            assertEquals(displayed.toSet(), overviewSessionOrder(displayed, true, null, Random(seed)).toSet())
        }
        assertEquals(displayed, overviewSessionOrder(displayed, false, "E12"))
        assertFalse("a hidden prompt must never be resurrected", "E100" in overviewSessionOrder(displayed, true, "E100"))
    }

    @Test fun returningToOverviewUsesStableLineThenNearestSurvivingPosition() {
        val saved = OverviewViewport("E2", 5, 17)
        assertEquals(2, restoreOverviewIndex(saved, listOf("3", "E2", "E5"), 1))
        assertEquals(1, restoreOverviewIndex(saved, listOf("3", "E5"), 0))
        assertEquals(0, restoreOverviewIndex(OverviewViewport(null, -1, 0), listOf("1"), 1))
        // Loading after an E prompt is not a real empty result; don't overwrite the saved position.
        assertNull(restoreOverviewIndex(saved, emptyList(), 0))
    }
}
