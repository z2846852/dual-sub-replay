package com.kienhoang.dualsubreplay.listening

import java.text.Normalizer
import org.json.JSONArray
import org.json.JSONObject

private const val MAX_IPA_CHARS = 96
private const val VERIFIED_WAV_INPUT = "dot_verified_wav_input"
private val ipaSymbols = Regex("[A-Za-z\\u00C0-\\u02FF\\u0300-\\u036F\\u1D00-\\u1DBF βθχ·.‿-]+")

internal data class PronunciationContrast(
    val standardPart: String,
    val heardPart: String,
    val evidence: String,
)

internal data class PronunciationHeard(
    val mode: String,
    val ipa: String,
    val description: String,
    val differences: List<PronunciationContrast>,
) {
    fun asJson(): JSONObject = JSONObject().put("provenance", VERIFIED_WAV_INPUT).put("mode", mode).put("ipa", ipa)
        .put("description", description)
        .put("differences", JSONArray(differences.map { item ->
            JSONObject().put("expected_ipa", item.standardPart).put("heard_ipa", item.heardPart).put("evidence", item.evidence)
        }))
}

internal fun cleanPronunciationIpa(value: String): String? {
    val normalized = Normalizer.normalize(value.trim(), Normalizer.Form.NFC)
    val bare = normalized.removeSurrounding("/").removeSurrounding("[", "]").trim()
    return bare.takeIf { it.isNotEmpty() && it.length <= MAX_IPA_CHARS && ipaSymbols.matches(it) }
}

/** Use the app's existing licensed dictionary strings; no spelling-to-IPA fallback. */
internal fun pronunciationIpaVariants(lookup: String?): List<String> =
    lookup.orEmpty().split(",").mapNotNull(::cleanPronunciationIpa).distinct()

private fun JSONObject.stringValue(key: String): String = (opt(key) as? String)?.trim().orEmpty()

/** Shape validation only. Caller must separately verify the original audio digest and assessment. */
internal fun parsePronunciationHeard(json: JSONObject?): PronunciationHeard? {
    json ?: return null
    if (json.opt("provenance") != VERIFIED_WAV_INPUT) return null
    val description = json.stringValue("description").take(500)
    val mode = json.stringValue("mode")
    if (mode == "uncertain" || mode == "approximate") {
        if (description.isBlank()) return null
        return PronunciationHeard(mode, "", description, emptyList())
    }
    if (mode != "ipa_estimate") return null
    val ipa = cleanPronunciationIpa(json.stringValue("ipa")) ?: return null
    val items = json.optJSONArray("differences")
    val differences = if (items == null) emptyList() else (0 until minOf(8, items.length())).mapNotNull { i ->
        val row = items.optJSONObject(i) ?: return@mapNotNull null
        val evidence = row.stringValue("evidence").take(500)
        val expectedText = row.stringValue("expected_ipa")
        val heardText = row.stringValue("heard_ipa")
        val expected = if (expectedText.isBlank()) "" else cleanPronunciationIpa(expectedText) ?: return@mapNotNull null
        val heard = if (heardText.isBlank()) "" else cleanPronunciationIpa(heardText) ?: return@mapNotNull null
        if (expected == heard || evidence.isBlank() || (heard.isNotBlank() && heard !in ipa)) return@mapNotNull null
        PronunciationContrast(expected, heard, evidence)
    }.distinct()
    return PronunciationHeard(mode, ipa, description, differences)
}

/** Only highlight contrasts that also line up with a locally trusted dictionary variant. */
internal fun matchingPronunciationContrasts(
    standards: List<String>,
    heard: PronunciationHeard?,
): List<PronunciationContrast> =
    heard?.differences.orEmpty().filter { segment ->
        standards.isNotEmpty() && heard?.ipa !in standards &&
            (segment.standardPart.isBlank() || standards.any { segment.standardPart in it })
    }
