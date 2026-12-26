package com.kienhoang.dualsubreplay.listening

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ListeningSyncPolicyTest {
    @Test
    fun onlySuccessStopsDailySyncAndManualRetryBypassesAutomaticBackoff() {
        val day = "2026-12-27"
        val firstFailure = 100_000L
        val backoff = ListeningSyncPolicy.RETRY_AFTER_FAILURE_MS
        assertTrue(ListeningSyncPolicy.dailySyncDue(day, null, 0, firstFailure, true))
        assertFalse(ListeningSyncPolicy.dailySyncDue(day, null, firstFailure, firstFailure + backoff - 1, true))
        assertTrue(ListeningSyncPolicy.dailySyncDue(day, null, firstFailure, firstFailure + backoff, true))
        assertTrue(ListeningSyncPolicy.dailySyncDue(day, null, firstFailure, firstFailure + 1, false))
        assertFalse(ListeningSyncPolicy.dailySyncDue(day, day, 0, firstFailure, true))
        assertTrue(ListeningSyncPolicy.dailySyncDue("2026-12-28", day, 0, firstFailure, true))
        assertTrue(ListeningSyncPolicy.dailySyncDue(day, null, firstFailure, firstFailure - 1, true))
    }

    @Test
    fun allUnsentRawAttemptsAreKeptForLaterDataCleaning() {
        assertTrue(ListeningSyncPolicy.mayUpload(synced = false))
        assertFalse(ListeningSyncPolicy.mayUpload(synced = true))
    }

    @Test
    fun onlyTheIdsExplicitlyReviewedCanUpload() {
        val approved = setOf("a", "c")
        assertTrue(ListeningSyncPolicy.approved("a", approved))
        assertFalse(ListeningSyncPolicy.approved("b", approved))
        assertFalse(ListeningSyncPolicy.approved("a", emptySet()))
    }

    @Test
    fun handpickedInsightsAndAutomaticChecksHaveSeparateCollections() {
        assertEquals("insights", ListeningSyncPolicy.remoteCollection("recall_insight"))
        assertEquals("events", ListeningSyncPolicy.remoteCollection("recall_checked"))
        assertEquals("events", ListeningSyncPolicy.remoteCollection("saved"))
    }

    @Test
    fun rawNotesUseOneValidatedUuidFilePerDate() {
        val path = ListeningSyncPolicy.rawPath("2026-11-24", "123e4567-e89b-12d3-a456-426614174000")
        assertEquals(
            "data/raw_inbox/2026-11-24/123e4567-e89b-12d3-a456-426614174000.json",
            path,
        )
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            ListeningSyncPolicy.rawPath("../secret", "123e4567-e89b-12d3-a456-426614174000")
        }
    }

    @Test
    fun errorMarkingIsCaseInsensitiveButIsSpecificToTheAttempt() {
        assertEquals(
            ListeningSyncPolicy.errorKey("a", "Across"),
            ListeningSyncPolicy.errorKey("a", "across"),
        )
        assertFalse(
            ListeningSyncPolicy.errorKey("a", "across") == ListeningSyncPolicy.errorKey("b", "across"),
        )
    }
    @org.junit.Test
    fun repeatedWrongAnswerCanonicalizationAndTimeWindow() {
        org.junit.Assert.assertEquals(
            ListeningRecallCheck.answerKey("Yes, there's one OF the street."),
            ListeningRecallCheck.answerKey("yes there is one of the street"),
        )
        org.junit.Assert.assertNotEquals(
            ListeningRecallCheck.answerKey("yes there is one on the street"),
            ListeningRecallCheck.answerKey("yes there is one of the street"),
        )
        org.junit.Assert.assertTrue(ListeningSyncPolicy.rapidRepeat(
            "2026-11-24T11:45:38+08:00", "2026-11-24T11:45:52+08:00",
        ))
        org.junit.Assert.assertFalse(ListeningSyncPolicy.rapidRepeat(
            "2026-11-24T11:45:38+08:00", "2026-11-25T11:52:04+08:00",
        ))
        org.junit.Assert.assertFalse(ListeningSyncPolicy.rapidRepeat("invalid", "invalid"))
    }
}
