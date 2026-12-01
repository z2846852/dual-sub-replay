package com.kienhoang.dualsubreplay.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptionAudioEvidenceTest {
    @Test fun manualChoiceDoesNotLeakToNextVideo() {
        assertEquals("en", sourcePreferenceForVideo("en", "one", "one"))
        assertEquals("auto", sourcePreferenceForVideo("en", "one", "two"))
        assertEquals("auto", sourcePreferenceForVideo("zh", null, "two"))
    }

    @Test fun translatedOrUnknownAudioIsNotAnEncounter() {
        assertTrue(captionAudioMatches("en-US", "en"))
        assertFalse(captionAudioMatches("en", "zh"))
        assertFalse(captionAudioMatches("en", null))
        assertFalse(captionAudioMatches(null, null))
    }
}
