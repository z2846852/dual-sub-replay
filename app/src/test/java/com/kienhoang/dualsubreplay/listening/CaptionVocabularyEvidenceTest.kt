package com.kienhoang.dualsubreplay.listening

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptionVocabularyEvidenceTest {
    @Test fun rawMatchesWholeTokensAndPhrases() {
        assertTrue(captionRawContains("I went across the street.", "across"))
        assertTrue(captionRawContains("I can FIGURE OUT the problem.", "figure out"))
        assertFalse(captionRawContains("The office is closed.", "of"))
        assertFalse(captionRawContains("We figure it out.", "figure out"))
        assertFalse(captionRawContains("Anything", ""))
    }
}
