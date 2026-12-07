package com.kienhoang.dualsubreplay.listening

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplayFeatureTest {
    @Test fun keysAreStableAndContainOnlyFeatureIds() {
        val expected = listOf(
            "open_360_course", "open_dictionary", "open_listening_practice",
            "open_review", "open_video_learning", "open_translation",
        )
        val actual = ReplayFeature.entries.map(ReplayFeature::key)
        assertEquals(expected, actual)
        assertEquals(actual.size, actual.toSet().size)
        assertTrue(actual.all { it.matches(Regex("[a-z][a-z0-9_]{1,39}")) })
    }
}
