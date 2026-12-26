package com.kienhoang.dualsubreplay.listening

import org.junit.Assert.*
import org.junit.Test

class ListeningPlaybackRetryStateTest {
    @Test fun failedAudioDoesNotFinishOrMoveTheListeningLine() {
        val state = ListeningPlaybackState(
            packId = "test-pack", currentLine = 7, playing = true,
            spokenStart = 2, spokenEnd = 5, hasWordTimings = true,
            voiceName = "Google", finished = true,
        )
        val error = state.retryFailure("播放器错误")
        assertEquals("test-pack", error.packId)
        assertEquals(7, error.currentLine)
        assertFalse(error.playing)
        assertTrue(error.paused)
        assertFalse(error.finished)
        assertEquals("播放器错误", error.error)
        assertNull(error.voiceName)
        assertFalse(error.hasWordTimings)
        assertEquals(0, error.spokenStart)
        assertEquals(0, error.spokenEnd)
    }

    @Test fun aSpelledWordWithoutCompletedAudioDoesNotUnlockMeaning() {
        val q = WordListeningQuestion("help", "Assist", null, listOf("Leave", "Assist", "Move", "Own"))
        val notHeard = WordDrillState().input(q, "help", audioPlayed = false)
        assertFalse(notHeard.recalled)
        assertFalse(notHeard.choose(q, "Assist").passed)
        assertTrue(notHeard.input(q, "help", audioPlayed = true).choose(q, "Assist").passed)
    }
}
