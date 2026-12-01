package com.kienhoang.dualsubreplay.listening

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WeaknessIndexTest {
    @Test fun substitutionAndContractions() {
        assertEquals(listOf(WeaknessKey("replace", "across", "of")),
            WeaknessIndex.differences("Yes, there is one across the street.", "Yes, there's one of the street."))
    }
    @Test fun omissionsAndInsertions() {
        assertTrue(WeaknessIndex.differences("I have a book", "I a book").contains(WeaknessKey("missing", "have", "")))
        assertTrue(WeaknessIndex.differences("I have a book", "I have a red book").contains(WeaknessKey("extra", "", "red")))
    }
    @Test fun stableKeysDoNotConfuseDifferentErrors() {
        assertTrue(WeaknessKey("replace","across","of").id != WeaknessKey("replace","across","on").id)
        assertTrue(WeaknessIndex.differences("Only about five minutes.", "only about 5 minutes").isEmpty())
    }
}
