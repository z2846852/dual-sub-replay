package com.kienhoang.dualsubreplay.listening

import com.kienhoang.dualsubreplay.data.SavedWord
import com.kienhoang.dualsubreplay.data.validClipRange
import org.json.JSONObject
import java.text.Normalizer
import java.util.Locale

/** Word identity for collection, not a dictation answer key. Keep actual token boundaries. */
internal fun collectedPhrase(raw: String): String? {
    val normalized = Normalizer.normalize(raw, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
        .replace('’', '\'').replace('‘', '\'').trim().replace(Regex("\\s+"), " ")
    return normalized.takeIf {
        it.length in 1..200 && it.matches(Regex("[a-z][a-z'-]{0,49}( [a-z][a-z'-]{0,49})*"))
    }
}

/** Context observations don't establish a meaning or a score. The text and location stay paired. */
internal data class VocabularyContext(
    val evidenceId: String,
    val sourceWordId: String = "",
    val source: String,
    val sentence: String,
    val translation: String = "",
    val sourceTitle: String = "",
    val packId: String = "",
    val lineId: String = "",
    val meaningHint: String = "",
    val videoId: String = "",
    val startMs: Long = -1,
    val endMs: Long = -1,
) {
    val hasOriginalClip: Boolean get() = validClipRange(videoId.takeIf { it.isNotBlank() }, startMs, endMs)
    val key: String get() = when {
        sourceWordId.isNotBlank() -> "card:" + sourceWordId
        source == "课件收藏" && packId.isNotBlank() && lineId.isNotBlank() -> "lesson:" + packId + "/" + lineId
        else -> "evidence:" + evidenceId
    }
}

internal object VocabularySource {
    fun metadata(word: SavedWord): JSONObject? {
        if (word.id.isBlank() || word.wordLanguage.lowercase(Locale.ROOT).substringBefore('-') != "en" || collectedPhrase(word.word) == null) return null
        return JSONObject().put("source_word_id", word.id).put("phrase_raw", word.word)
            .put("sentence", word.sentence).put("translation", word.translatedSentence.orEmpty())
            .put("source_meaning", word.meaning).put("source_title", word.sourceTitle.orEmpty())
            .put("translated_selection", word.translated)
            .put("video_id", word.videoId.orEmpty())
            .put("start_ms", word.startMs).put("end_ms", word.endMs)
    }

    /** Only correct a legacy projection from the exact canonical source card, never from spelling guesses. */
    fun resolved(event: JSONObject, metadata: JSONObject?): JSONObject {
        if (event.optString("type") != "saved" || metadata == null) return event
        val sourceId = event.optString("source_word_id")
        val old = event.optString("word")
        val raw = metadata.optString("phrase_raw")
        val phrase = collectedPhrase(raw) ?: return event
        if (sourceId.isBlank() || sourceId != metadata.optString("source_word_id") ||
            event.optString("sentence") != metadata.optString("sentence")) return event
        val oldRepresentation = raw.lowercase(Locale.ROOT).trim().replace(Regex("[^a-z'-]"), "")
        if (old != phrase && old != oldRepresentation) return event
        // A copied display projection. Keep immutable saved event, IDs, historical scores and remote payload untouched.
        return JSONObject(event.toString()).apply {
            metadata.keys().forEach { name -> put(name, metadata.get(name)) }
            put("word", phrase)
        }
    }

    fun context(event: JSONObject): VocabularyContext? {
        val text = event.optString("sentence")
        if (text.isBlank()) return null
        val pack = event.optString("dialogue_id")
        val sourceId = event.optString("source_word_id")
        return VocabularyContext(
            evidenceId = event.optString("id"), sourceWordId = sourceId,
            source = when {
                event.optBoolean("translated_selection") -> "译文选词（原声语言未证明）"
                event.optString("video_id").isNotBlank() -> "视频字幕"
                sourceId.isNotBlank() -> "原收藏词卡"
                else -> "课件收藏"
            },
            sentence = text, translation = event.optString("translation"),
            sourceTitle = event.optString("source_title"), packId = pack,
            lineId = event.optString("line_id"), meaningHint = event.optString("source_meaning"),
            videoId = event.optString("video_id"), startMs = event.optLong("start_ms", -1),
            endMs = event.optLong("end_ms", -1),
        )
    }
}
