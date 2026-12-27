package com.kienhoang.dualsubreplay.listening

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PronunciationFocusMeaningTest {
    @Test fun promptMeaningWinsWithoutTouchingDictionaryOrStarter() {
        assertEquals("给我一点时间。", exactPracticeMeaning("Give me time.", " 给我一点时间。 ",
            { error("should not consult starter list") }, { error("should not open dictionary") }))
    }
    @Test fun starterIsAvailableOfflineAndWordsKeepFullDefinition() {
        assertEquals("take along\n携带", exactPracticeMeaning(" Bring ", null,
            { if (it == "bring") "take along\n携带" else null }, { error("should not open dictionary") }))
        assertEquals("to carry\nto lead", exactPracticeMeaning("take", null, { null },
            { listOf("to carry", " to carry ", " ", "to lead") }))
    }
    @Test fun wordInsideUntranslatedSentenceDoesNotImpersonateItsMeaning() {
        val queried = mutableListOf<String>()
        assertNull(exactPracticeMeaning("I  learn.", " ", { null }, { key ->
            queried += key; if (key == "learn") listOf("study") else emptyList()
        }))
        assertEquals(listOf("i learn."), queried)
    }
    @Test fun actualCore360DefinitionAndChineseAnswerAppearTogether() {
        assertEquals("To take something or someone with you to a place.\n把某物或某人带到某个地方。",
            exactPracticeMeaning(" Bring ", null, ::corePracticeMeaning, { error("should not open dictionary") }))
        assertNull(corePracticeMeaning("We can bring it home."))
    }
}
