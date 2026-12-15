package com.kienhoang.dualsubreplay.listening

import org.junit.Assert.*
import org.junit.Test

class PronunciationPhonesTest {
    @Test fun ipaAndKkChangeDisplayWithoutChangingSound() {
        val ipa = pronunciationSymbols("ˈɡoʊ", useKk = false, standard = true)
        val kk = pronunciationSymbols("ˈɡoʊ", useKk = true, standard = true)
        assertEquals("/ˈɡoʊ/", ipa.formatted)
        assertEquals("[ˈgo]", kk.formatted)
        assertEquals(listOf(null, "261", "6f_28a"), ipa.phones.map { it.sample })
        assertEquals(ipa.phones.map { it.sample }, kk.phones.map { it.sample })
    }

    @Test fun exactPhonesMapAndUnsupportedNarrowTranscriptionIsPreserved() {
        val original = pronunciationSymbols("t͡ʃiːr", useKk = true, standard = false, differences = listOf("iː"))
        assertEquals("/t͡ʃiːr/", original.formatted)
        assertEquals(listOf("74_283", null, "72"), original.phones.map { it.sample })
        assertTrue(original.phones[1].contrast)
        val model = pronunciationSymbols("drɔɪ", useKk = true, standard = true)
        assertEquals("[drɔɪ]", model.formatted)
        assertEquals(listOf("64", "279", "254_26a"), model.phones.map { it.sample })
    }

    @Test fun matchingRepeatedPhoneDoesNotInventAnUnderlineTarget() {
        val phones = pronunciationSymbols("tɛst", useKk = false, standard = true, differences = listOf("t")).phones
        assertFalse(phones.any { it.contrast })
        assertEquals(phones.first().sample, phones.last().sample)
    }
}
