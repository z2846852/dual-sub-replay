package com.kienhoang.dualsubreplay.ui

import android.content.Context
import com.kienhoang.dualsubreplay.translation.GoogleWebTranslator
import com.kienhoang.dualsubreplay.translation.OnDeviceTranslator
import com.kienhoang.dualsubreplay.translation.googleBatches
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

internal const val LIVE_ON_DEVICE_CHOICE = "live_on_device"
private const val LIVE_GOOGLE_WAIT_MS = 4_500L

internal suspend fun liveBilingualTranslate(
    context: Context,
    google: GoogleWebTranslator,
    local: OnDeviceTranslator,
    choice: String,
    target: String,
    sourceText: String,
): SelectedTranslation = translateLiveBilingual(
    text = sourceText,
    target = target,
    choice = choice,
    googleBatch = { source, destination, texts ->
        googleBatches(texts).forEach { google.translateNextBatch(source, destination, it) }
        texts.map { google.cachedTranslation(source, destination, it) }
    },
    localBatch = { source, destination, texts ->
        local.withSession(source, destination) { translate -> texts.map { translate(it) } }
    },
    ai = { source, destination, input ->
        translateWithChoice(context, google, local, choice, source, destination, input, rememberOnDisk = false)
    },
)

/** One stable input snapshot, one output direction. Callers own cancellation/versioning across edits. */
internal suspend fun translateLiveBilingual(
    text: String,
    target: String,
    choice: String,
    googleBatch: suspend (String, String, List<String>) -> List<String?>,
    localBatch: suspend (String, String, List<String>) -> List<String?>,
    ai: suspend (String, String, String) -> SelectedTranslation,
): SelectedTranslation {
    require(target == "en" || target == "zh")
    if (liveForeignRuns(text, target).isEmpty()) return SelectedTranslation(text, "原文")
    val other = if (target == "en") "zh" else "en"
    val mixed = liveForeignRuns(text, other).isNotEmpty()

    if (choice == GOOGLE_TRANSLATION_CHOICE) {
        // Auto is worth trying on the full sentence for word order and idioms; it can still
        // classify a mixed sentence as the target language and silently leave fragments untouched.
        val online = withTimeoutOrNull(LIVE_GOOGLE_WAIT_MS) {
            try {
                val whole = googleBatch(if (mixed) "auto" else other, target, listOf(text))
                    .singleOrNull()?.takeIf(String::isNotBlank)
                repairLiveTranslation(whole ?: text, target, other, if (mixed) text else null, googleBatch)
            } catch (_: IOException) {
                null
            }
        }
        if (online != null) return SelectedTranslation(online, "Google")
    } else if (choice != LIVE_ON_DEVICE_CHOICE) {
        // Same explicitly chosen AI only. Never send its failed request on to a different service.
        val whole = ai(if (mixed) "mixed Chinese and English" else other, target, text)
        val result = repairLiveTranslation(whole.text, target, other) { source, destination, texts ->
            texts.map { ai(source, destination, it).text }
        } ?: throw IOException("有一段没译完整，可以重试")
        return whole.copy(text = result)
    }

    return SelectedTranslation(
        repairLiveTranslation(text, target, other, translateBatch = localBatch)
            ?: throw IOException("有一段没译完整，可以重试"),
        "离线",
    )
}

internal data class LiveForeignRun(val start: Int, val end: Int)

// Keep names such as ChatGPT/AI and functional URLs/e-mail addresses as written. Full words and
// phrases like 'I want to improve' are not exempt just because the original includes Chinese.
private val liveTokens = Regex(
    """(?i:https?://|www\.)[^\s\p{IsHan}，。；！？、（）]+|[\w.+%-]+@[\w.-]+\.[A-Za-z]{2,}|""" +
        """\p{IsLatin}[\p{IsLatin}\p{M}\p{Nd}'’_-]*|\p{IsHan}+""",
)
private val usualAcronyms = setOf(
    "AI", "API", "APK", "CPU", "GB", "GPT", "GPU", "HTML", "HTTP", "HTTPS", "IME",
    "MB", "PC", "RAM", "SDK", "SQL", "TTS", "UI", "URL", "USB", "VPN",
)
private val camelName = Regex("[A-Za-z0-9]*[a-z][A-Z][A-Za-z0-9_-]*")

/** UTF-16 offsets for translatable source-language runs; punctuation between same-language words stays in the run. */
internal fun liveForeignRuns(text: String, target: String): List<LiveForeignRun> = buildList {
    var start = -1
    var end = -1
    fun flush() {
        if (start >= 0) add(LiveForeignRun(start, end))
        start = -1
    }
    liveTokens.findAll(text).forEach { match ->
        val token = match.value
        val isHan = Character.UnicodeScript.of(token.codePointAt(0)) == Character.UnicodeScript.HAN
        val isProtected = token.contains('@') ||
            (token.startsWith("http", ignoreCase = true) && token.contains("://")) ||
            token.startsWith("www.", ignoreCase = true) ||
            token in usualAcronyms || token.substringBefore('-') in usualAcronyms || camelName.matches(token)
        if (!isProtected && isHan == (target == "en")) {
            if (start >= 0 && text.substring(end, match.range.first).any { it == '\r' || it == '\n' }) flush()
            if (start < 0) start = match.range.first
            end = match.range.last + 1
        } else {
            flush()
        }
    }
    flush()
}

private suspend fun repairLiveTranslation(
    candidate: String,
    target: String,
    other: String,
    contextualInput: String? = null,
    translateBatch: suspend (String, String, List<String>) -> List<String?>,
): String? {
    if (candidate.isBlank()) return null
    val ranges = liveForeignRuns(candidate, target)
    if (ranges.isEmpty()) return candidate
    val phrases = ranges.map { candidate.substring(it.start, it.end) }
    // In the same rescue request, try forcing the other source language on the whole text.
    // This often keeps the syntax more natural than stitching separate word groups.
    val queries = (listOfNotNull(contextualInput) + phrases).distinct()
    val byPhrase = queries.zip(translateBatch(other, target, queries)).toMap()
    contextualInput?.let(byPhrase::get)?.takeIf(String::isNotBlank)?.let {
        if (liveForeignRuns(it, target).isEmpty()) return it
    }
    val rebuilt = buildString {
        var cursor = 0
        ranges.zip(phrases).forEach { (range, phrase) ->
            val result = byPhrase[phrase]?.trim()?.takeIf(String::isNotBlank) ?: return null
            if (liveForeignRuns(result, target).isNotEmpty()) return null
            append(candidate, cursor, range.start)
            if (target == "en" && lastOrNull()?.isLetterOrDigit() == true && result.first().isLetterOrDigit()) append(' ')
            append(result)
            if (target == "en" && result.last().isLetterOrDigit() &&
                candidate.getOrNull(range.end)?.isLetterOrDigit() == true
            ) append(' ')
            cursor = range.end
        }
        append(candidate, cursor, candidate.length)
    }
    return if (target == "en") {
        rebuilt.replace('，', ',').replace('。', '.').replace('！', '!').replace('？', '?')
    } else {
        rebuilt.replace(Regex("""(\p{IsHan})[ \t]+(?=\p{IsHan})"""), "$1")
    }
}
