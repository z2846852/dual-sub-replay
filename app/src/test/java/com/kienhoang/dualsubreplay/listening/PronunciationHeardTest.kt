package com.kienhoang.dualsubreplay.listening

import com.kienhoang.dualsubreplay.data.englishIpa
import com.kienhoang.dualsubreplay.data.readEnglishIpa
import java.io.File
import java.text.Normalizer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PronunciationHeardTest {
    private fun item(mode: String = "ipa_estimate", description: String = "") =
        JSONObject().put("mode", mode).put("provenance", "dot_verified_wav_input")
            .put("ipa", "dɹaɪvʌ").put("description", description)

    @Test fun consistentDifferencesRequireActualIpaSpansAndDictionaryVariant() {
        val rows = JSONArray().put(JSONObject().put("expected_ipa", "ɝ").put("heard_ipa", "ʌ").put("evidence", "synthetic"))
            .put(JSONObject().put("expected_ipa", "b").put("heard_ipa", "d").put("evidence", "unmatched dictionary"))
            .put(JSONObject().put("expected_ipa", "ɝ").put("heard_ipa", "z").put("evidence", "unmatched readback"))
            .put(JSONObject().put("expected_ipa", "aɪ").put("heard_ipa", "aɪ").put("evidence", "identical"))
        val parsed = parsePronunciationHeard(item().put("differences", rows))
        assertEquals("dɹaɪvʌ", parsed?.ipa)
        assertEquals(listOf("synthetic"),
            matchingPronunciationContrasts(listOf("ˈdraɪvɝ"), parsed).map { it.evidence })
        assertTrue(matchingPronunciationContrasts(emptyList(), parsed).isEmpty())
        assertEquals(parsed, parsePronunciationHeard(parsed?.asJson()))
        assertTrue(matchingPronunciationContrasts(listOf("ˈdraɪvɝ", "dɹaɪvʌ"), parsed).isEmpty())
    }

    @Test fun missingOrNonIpaNeverBecomesIpa() {
        assertNull(parsePronunciationHeard(null))
        assertNull(parsePronunciationHeard(JSONObject().put("ipa", "dɹaɪvʌ")))
        assertNull(parsePronunciationHeard(item().put("ipa", "driver\nI guessed from spelling:")))
        assertNull(parsePronunciationHeard(item("uncertain")))
        assertEquals("", parsePronunciationHeard(item("uncertain", "sample not clear"))?.ipa)
        assertEquals("", parsePronunciationHeard(item("approximate", "last sound unclear"))?.ipa)
    }

    @Test fun standardVariantsStayDistinctAndNormalized() {
        assertEquals(listOf("rɛd", "rid"), pronunciationIpaVariants("/rɛd/, /rid/"))
        assertEquals(listOf("ˈdʒɑvə"), pronunciationIpaVariants("/ˈdʒɑvə/"))
        assertEquals(listOf("θɪŋk"), pronunciationIpaVariants("/θɪŋk/"))
        assertEquals(listOf("wɪð", "wɪθ"), pronunciationIpaVariants("/wɪð/, /wɪθ/"))
        assertEquals("dɹaɪvɚ", cleanPronunciationIpa("[dɹaɪvɚ]"))
        assertEquals(listOf("ə̃"), pronunciationIpaVariants("/ə̃/, /ə̃/"))
        assertTrue(pronunciationIpaVariants(null).isEmpty())
    }

    @Test fun everyVariantInActualBundledDictionarySurvivesTheComparisonParser() {
        val asset = listOf(File("src/main/learner-data/en-ipa.txt"), File("app/src/main/learner-data/en-ipa.txt"))
            .firstOrNull { it.isFile } ?: error("Bundled English IPA asset not found")
        val entries = asset.inputStream().use(::readEnglishIpa)
        assertTrue("Require the bundled dictionary, not a fixture", entries.size > 30_000)
        val mismatches = entries.mapNotNull { (word, raw) ->
            val expected = raw.split(',').filter { it.isNotBlank() }
                .map { Normalizer.normalize(it.trim(), Normalizer.Form.NFC) }.distinct()
            val actual = pronunciationIpaVariants(englishIpa(entries, word))
            if (expected == actual) null else "$word: $expected -> $actual"
        }
        assertTrue("Lost or changed dictionary variants: " + mismatches.take(20).joinToString(), mismatches.isEmpty())
    }
}
