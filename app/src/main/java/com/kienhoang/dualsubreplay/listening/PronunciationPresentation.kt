package com.kienhoang.dualsubreplay.listening

import org.json.JSONObject

/** Display only. Never use these values to score, remove, or refill a word. */
internal fun pronunciationStage(status: String, result: JSONObject?): String {
    // Legacy rows can still carry a categorical grade alongside a later withdrawal. The
    // evidence flag wins over that stale colour, irrespective of how the record was imported.
    if (status != "local" && result != null && (result.optBoolean("withdrawn") || result.optBoolean("provisional"))) return "review"
    if (status != "uncertain") return status
    if (result == null) return "review"
    val heard = parsePronunciationHeard(result.optJSONObject("heard"))
    return when (heard?.mode) {
        "ipa_estimate" -> "heard"
        "approximate" -> "impression"
        else -> "uncertain"
    }
}

internal fun JSONObject.pronunciationStageFor(attempt: JSONObject?) =
    pronunciationStage(attemptStatus(attempt), attempt?.optJSONObject("result"))

internal fun JSONObject.practiceStage(word: JSONObject): String {
    // A local-only recording is available for replay but never replaces a graded attempt.
    val attempt = word.latest() ?: word.attempts().lastOrNull { it.withheld() && !it.optBoolean("retest") }
    return pronunciationStageFor(attempt)
}

internal fun pronunciationStageLabel(status: String): String = when (status) {
    "green" -> "通过"
    "yellow" -> "轻微偏差"
    "red" -> "明显错误"
    "assisted" -> "跟读达标"
    "local" -> "仅本机"
    "heard" -> "听辨未评分"
    "impression" -> "仅有听感"
    "review" -> "待核实"
    "uncertain" -> "不确定"
    "pending" -> "待分析"
    "recorded" -> "待上传"
    else -> "未录"
}

// "note" can contain a blind readback followed by the complete evidence a second time.
internal fun pronunciationFeedback(result: JSONObject?): String {
    result ?: return ""
    val evidence = (result.opt("evidence") as? String).orEmpty().trim()
    val note = (result.opt("note") as? String).orEmpty().trim()
    return when {
        evidence.isEmpty() -> note
        note.isEmpty() || note in evidence -> evidence
        evidence in note -> note
        else -> "$evidence\n$note"
    }
}
