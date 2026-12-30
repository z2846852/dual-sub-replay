package com.kienhoang.dualsubreplay.listening

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONObject

internal data class VoiceSample(val word: JSONObject, val attempt: JSONObject, val result: JSONObject) {
    val assisted = (attempt.opt("user_shadow") as? Boolean) ?:
        (attempt.actualShadow() || result.optString("status") == "assisted")
    val passed = result.optString("status") in setOf("green", "assisted")
    val time = runCatching { Instant.parse(attempt.optString("created_at")) }.getOrNull()
    val score = result.numericPronunciationScore()
}

internal fun JSONObject.voiceSample(a: JSONObject): VoiceSample? {
    val r = a.optJSONObject("result") ?: return null
    if (a.withheld() || r.optBoolean("withdrawn") || r.optBoolean("provisional") ||
        (r.opt("evidence") as? String).isNullOrBlank() || a.opt("reference_played") !is Boolean ||
        r.optString("status") !in setOf("red", "yellow", "green", "assisted")) return null
    return VoiceSample(this, a, r)
}

internal fun JSONObject.currentWeakness(): VoiceSample? {
    // Only an independent pass clears a previous miss. A good imitation cannot do that.
    val rows = attempts().asReversed().asSequence().mapNotNull { voiceSample(it) }
    return rows.firstOrNull { !it.passed || !it.assisted }?.takeUnless { it.passed }
}

internal fun JSONObject.needsIndependentPractice(): Boolean {
    val a = latest() ?: return false
    val sample = voiceSample(a) ?: return false
    return !sample.passed || sample.assisted
}

internal fun trainingSet(active: List<JSONObject>, now: Long, recent: (Int) -> Boolean): List<Int> =
    active.filter { word ->
        val last = word.latest()
        !recent(word.wordId()) && (last == null && word.attempts().isEmpty() ||
            word.needsIndependentPractice() && runCatching {
                now - Instant.parse(last!!.getString("created_at")).toEpochMilli() >= PRONUNCIATION_RETEST_AFTER_MILLIS
            }.getOrDefault(false))
    }.sortedWith(compareBy<JSONObject> { when (it.outcome()) {
        "red" -> 0
        "yellow" -> 1
        "assisted", "green" -> 2
        else -> 3
    } }.thenBy { it.latest()?.optString("created_at") }).take(8).map { it.wordId() }

internal fun voiceTrend(samples: List<VoiceSample>, zone: ZoneId): Map<LocalDate, List<VoiceSample>> =
    samples.filter { it.time != null && it.score != null }
        .groupBy { requireNotNull(it.time).atZone(zone).toLocalDate() }.toSortedMap()

internal fun voiceEdges(sample: VoiceSample, standards: List<String>): List<String> {
    val heard = parsePronunciationHeard(sample.result.optJSONObject("heard"))
    val contrasts = matchingPronunciationContrasts(standards, heard).map {
        it.standardPart.ifEmpty { "∅" } + " → " + it.heardPart.ifEmpty { "∅" }
    }
    val tags = sample.result.optJSONArray("error_tags")?.strings().orEmpty().map {
        when (it) {
            "vowel_quality" -> "元音音质"
            "final_consonant" -> "词尾辅音"
            "stress", "word_stress" -> "单词重音"
            "aspiration" -> "送气"
            "consonant_cluster" -> "辅音连缀"
            else -> it.replace('_', ' ')
        }
    }
    return (contrasts + tags).distinct().ifEmpty { listOf("未分类偏差") }
}
