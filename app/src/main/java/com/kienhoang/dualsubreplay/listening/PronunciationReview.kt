package com.kienhoang.dualsubreplay.listening

import org.json.JSONObject

internal enum class ReadingCause(val label: String) {
    CLEAR("无明显错误"), PRONUNCIATION("发音偏差"), STRESS("重音 / 节奏"),
    MISREAD("读成别的词"), SKIPPED("漏读 / 多读"), UNKNOWN_WORD("不认识 / 不会读"),
    SHADOW_GAIN("跟读后改善"), NO_MODEL("没跟读 / 没听示范"), SLIP("口误"), AUDIO("录音问题"), UNCERTAIN("待确认"),
}

internal fun readingCause(key: String): ReadingCause? = ReadingCause.entries.find { it.name == key }
internal fun JSONObject.actualShadow(): Boolean = optBoolean("reference_played")
internal fun JSONObject.reviewShadow(): Boolean = (opt("user_shadow") as? Boolean) ?: actualShadow()
internal fun JSONObject.reviewModeLabel() = if (reviewShadow()) "跟读" else "朗读"
internal fun JSONObject.validReview(): JSONObject? = optJSONObject("result")?.takeUnless {
    it.optBoolean("withdrawn") || it.optBoolean("provisional") || it.optString("evidence").isBlank()
}

internal fun JSONObject.suggestedCause(): ReadingCause? {
    val review = validReview() ?: return null
    if (review.optString("status") == "uncertain") {
        return if (review.optJSONObject("review_detail")?.optString("cause") == "AUDIO") ReadingCause.AUDIO
        else ReadingCause.UNCERTAIN
    }
    readingCause(review.optJSONObject("review_detail")?.optString("cause").orEmpty())?.let { return it }
    if (review.optString("status") in setOf("green", "assisted")) return ReadingCause.CLEAR
    val tags = review.optJSONArray("error_tags")?.strings().orEmpty()
    return when {
        tags.any { it in setOf("audio_quality", "clipping", "noise") } -> ReadingCause.AUDIO
        tags.any { it in setOf("word_omission", "word_insertion") } -> ReadingCause.SKIPPED
        tags.any { it in setOf("stress", "word_stress", "rhythm", "fluency") } -> ReadingCause.STRESS
        tags.any { it in setOf("vowel_quality", "final_consonant", "vowel_length", "consonant_cluster",
            "consonant_quality", "consonant_substitution", "aspiration", "syllable_omission") } -> ReadingCause.PRONUNCIATION
        else -> ReadingCause.UNCERTAIN
    }
}

internal fun JSONObject.effectiveCause(): ReadingCause? =
    readingCause(optString("user_cause")) ?: suggestedCause()

internal val readingToken = Regex("[A-Za-z0-9]+(?:['’][A-Za-z0-9]+)*")
private fun String.tokens() = readingToken.findAll(this).map { it.value.lowercase().replace('’', '\'') }.toList()

// One mark per target token. An exact transcription indicates intelligibility, not perfect phonetics.
// Without verified per-word feedback, align against the sealed transcript, keeping insertions separate.
internal fun alignedReadingMarks(target: String, heard: String): String {
    val a = target.tokens()
    val b = heard.tokens()
    if (a.isEmpty() || b.isEmpty() || a.size > 200 || b.size > 240) return ""
    val cost = Array(a.size + 1) { i -> IntArray(b.size + 1) { j -> i + j } }
    for (i in 1..a.size) for (j in 1..b.size) {
        cost[i][j] = if (a[i-1] == b[j-1]) cost[i-1][j-1]
        else 1 + minOf(cost[i-1][j-1], cost[i-1][j], cost[i][j-1])
    }
    var i = a.size
    var j = b.size
    val uncertain = '?' in heard.trimEnd().dropLast(1) || '[' in heard || '/' in heard
    val marks = CharArray(i) { '?' }
    while (i > 0 && j > 0) {
        when {
            a[i-1] == b[j-1] -> { marks[i-1] = '='; i--; j-- }
            cost[i][j] == 1 + cost[i][j-1] -> j--
            cost[i][j] == 1 + cost[i-1][j] -> i--
            else -> { marks[i-1] = if (uncertain) '?' else '!'; i--; j-- }
        }
    }
    return marks.concatToString()
}

internal fun validReadingMarks(text: String, marks: String) = marks.isNotEmpty() &&
    marks.length == readingToken.findAll(text).count() && marks.all { it in "=!?." }

internal fun JSONObject.sentenceMarks(target: String): String {
    val review = validReview() ?: return ""
    if (review.optString("status") == "uncertain") return ""
    val marks = review.optJSONObject("review_detail")?.optString("marks").orEmpty()
    return if (validReadingMarks(target, marks)) marks else alignedReadingMarks(target, review.optString("heard_text"))
}

internal fun JSONObject.applyReadingDetail(text: String, detail: JSONObject): Boolean {
    val review = validReview() ?: return false
    val cause = readingCause(detail.optString("cause")) ?: return false
    val marks = detail.optString("marks")
    if (marks.isNotEmpty() && !validReadingMarks(text, marks)) return false
    val old = review.optJSONObject("review_detail")
    if (old != null && old.optString("cause") == cause.name && old.optString("marks") == marks) return false
    review.put("review_detail", JSONObject().put("cause", cause.name).put("marks", marks))
    return true
}

internal fun JSONObject.applyReadingSupplements(input: JSONObject, hashes: Map<String, String>): Int {
    require(input.getInt("schema_version") == 1)
    val records = input.getJSONArray("items").rows()
    val details = records.associateBy { it.getString("attempt_id") }
    require(details.size == records.size)
    return allAttempts().count { (entry, a) ->
        val id = a.getString("attempt_id")
        val detail = details[id] ?: return@count false
        val hash = hashes[id] ?: return@count false
        hash == detail.optString("audio_sha256") && a.optString("batch_id").isNotBlank() &&
            a.optString("batch_id") == detail.optString("batch_id") && entry.wordText() == detail.optString("target") &&
            a.applyReadingDetail(entry.wordText(), detail)
    }
}

// Compare the latest scored takes of this exact prompt. Keep retests in their own round.
// Earlier attempts stay visible in history, including a mode the user corrected by hand.
internal data class ReadingComparison(val solo: Int, val shadow: Int)

internal fun JSONObject.compareReadingModes(retest: Boolean): ReadingComparison? {
    var solo: Int? = null
    var shadow: Int? = null
    for (a in attempts().asReversed()) {
        if (a.withheld() || a.optBoolean("retest") != retest || a.opt("reference_played") !is Boolean) continue
        val score = a.validReview()?.numericPronunciationScore() ?: continue
        if (a.reviewShadow()) {
            if (shadow == null) shadow = score
        } else if (solo == null) solo = score
        if (solo != null && shadow != null) return ReadingComparison(solo, shadow)
    }
    return null
}

// Older reviews often contain a perfectly intelligible transcript but call out a
// specific segment. Only flag an explicit nearby cue on an unambiguous occurrence.
// This is a reading aid, never persisted as an AI verdict or used to change the grade.
private val soundCue = Regex(
    """^\s*[的]?\s*(?:中间|首音|起音|元音|辅音|尾音|词尾|重音|开头|结尾|音节|末尾|开口|收尾|末音|弱读|前半|后半|音头|音尾)?\s*(?:更?接?近似?|偏|不清|不够|未听|没听|漏|读成|听成|听似|弱了|过重|过轻|混淆|停开|犹豫|难辨|不稳|不明显|不完整|丢失|脱落|少了|滑向|有点短|太短|太长|需加强)"""
)
internal fun evidenceCues(text: String, evidence: String): Set<Int> {
    val words = text.tokens()
    val unique = words.groupingBy { it }.eachCount()
    return readingToken.findAll(evidence).mapNotNull { token ->
        val word = token.value.lowercase().replace('’', '\'')
        if (unique[word] != 1) return@mapNotNull null
        val tail = evidence.drop(token.range.last + 1).take(32)
        words.indexOf(word).takeIf { soundCue.containsMatchIn(tail) }
    }.toSet()
}

internal data class WordSignals(
    val ai: String, val local: String, val cues: Set<Int>, val explicit: Boolean,
) {
    fun label(i: Int): String = when (ai.getOrNull(i)) {
        '!' -> "AI 建议重练"
        '?' -> "AI 存疑"
        '=' -> when {
            i in cues -> "可辨 · 反馈提及偏差"
            explicit -> "AI 可辨"
            else -> "盲听吻合"
        }
        else -> "未逐词判断"
    }

    fun display(): String {
        if (ai.isEmpty()) return local.map { if (it == '=') 'L' else it }.joinToString("")
        return ai.mapIndexed { i, a ->
            when {
                a != '=' -> a
                i in cues -> '~'
                local.getOrNull(i) == '=' -> '*'
                local.getOrNull(i) in listOf('+', '?') -> 'D'
                else -> '='
            }
        }.joinToString("")
    }
}

internal fun JSONObject.wordSignals(target: String, expression: Boolean = true): WordSignals {
    val review = validReview()
    val local = localPhones()?.optString("marks").orEmpty().takeIf { marks ->
        marks.length == readingToken.findAll(target).count() && marks.all { it in "=+?." }
    }.orEmpty()
    val ai = if (expression) sentenceMarks(target) else when (review?.optString("status")) {
        "green", "assisted" -> "="
        "red", "yellow" -> "!"
        else -> ""
    }
    val explicit = !expression || validReadingMarks(target, review?.optJSONObject("review_detail")?.optString("marks").orEmpty())
    val cues = if (ai.isBlank() || !expression) emptySet() else evidenceCues(target, review?.optString("evidence").orEmpty())
    return WordSignals(ai, local, cues, explicit)
}
