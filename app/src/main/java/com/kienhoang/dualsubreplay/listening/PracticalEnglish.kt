package com.kienhoang.dualsubreplay.listening

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

internal data class PracticalWord(val id: String, val phrase: String, val meaning: String,
    val example: String, val translation: String, val category: String, val scene: String,
    val contexts: List<VocabularyContext> = emptyList())
internal data class PracticalReading(val id: String, val title: String, val scene: String,
    val text: String, val question: String, val options: List<String>, val correct: Int,
    val explanation: String, val vocabularyIds: List<String>)
internal data class PracticalTopic(val id: String, val scene: String, val en: String, val zh: String,
    val vocabularyIds: List<String>)
internal data class PracticalContent(val words: List<PracticalWord>, val readings: List<PracticalReading>,
    val topics: List<PracticalTopic>) {
    companion object {
        val empty = PracticalContent(emptyList(), emptyList(), emptyList())
        fun parse(data: JSONObject): PracticalContent {
            require(data.optInt("schema_version") == 1)
            val words = objects(data.getJSONArray("vocabulary"), 5000).map { x ->
                PracticalWord(id(x), str(x,"phrase",200), str(x,"meaning",1000), str(x,"example",1000),
                    str(x,"example_zh",1000),str(x,"category",80),str(x,"scene",80))
            }
            val readings = objects(data.getJSONArray("reading"), 1000).map { x ->
                val options = strings(x.getJSONArray("options"), 8)
                val correct = x.getInt("correct_index")
                require(options.size in 2..8 && correct in options.indices && options.distinct().size == options.size)
                PracticalReading(id(x),str(x,"title",150),str(x,"scene",80),str(x,"text",5000),
                    str(x,"question_zh",500),options,correct,str(x,"explanation_zh",1000),
                    strings(x.getJSONArray("vocabulary_ids"), 100))
            }
            val topics = objects(data.getJSONArray("topics"), 1000).map { x ->
                PracticalTopic(id(x),str(x,"scene",80),str(x,"prompt_en",1000),str(x,"prompt_zh",1000),
                    strings(x.getJSONArray("vocabulary_ids"),100))
            }
            val ids = words.map { it.id }.toSet()
            require(ids.size == words.size && readings.map { it.id }.distinct().size == readings.size &&
                topics.map { it.id }.distinct().size == topics.size)
            require((readings.flatMap { it.vocabularyIds } + topics.flatMap { it.vocabularyIds }).all { it in ids })
            return PracticalContent(words,readings,topics)
        }
    }
}
private fun objects(a: JSONArray, max: Int): List<JSONObject> {
    require(a.length() <= max)
    return (0 until a.length()).map { a.getJSONObject(it) }
}
private fun strings(a: JSONArray, max: Int): List<String> {
    require(a.length() <= max)
    return (0 until a.length()).map { a.getString(it).also { s -> require(s.isNotBlank() && s.length <= 1000) } }
}
private fun str(x: JSONObject, key: String, max: Int): String =
    x.getString(key).also { require(it.isNotBlank() && it.length <= max) }
private fun id(x: JSONObject): String = x.getString("id").also { require(it.matches(Regex("[A-Za-z0-9_-]{1,100}"))) }
internal data class SpeakingFeedback(val rawId: String,val digest: String,val minimal: String,val natural: String,
    val feedback: String,val expressions: List<Pair<String,String>>) {
    companion object {
        fun parse(data: JSONObject): List<SpeakingFeedback> {
            require(data.optInt("schema_version") == 1)
            val rows = objects(data.getJSONArray("reviews"), 10000).map { x ->
                val rawId = str(x,"raw_id",36)
                val digest = str(x,"source_sha256",64)
                require(rawId.matches(Regex("[0-9a-fA-F-]{36}")) && digest.matches(Regex("[a-f0-9]{64}")))
                SpeakingFeedback(rawId,digest,str(x,"minimal",15000),str(x,"natural",15000),
                    str(x,"feedback_zh",6000), objects(x.getJSONArray("expressions"),100)
                        .map { str(it,"phrase",200) to str(it,"meaning",1000) })
            }
            require(rows.map { it.rawId }.distinct().size == rows.size)
            return rows
        }
    }
    fun matches(raw: JSONObject): Boolean = raw.optString("id") == rawId &&
        digest == practicalDigest(raw.optString("text"))
}
internal fun practicalDigest(text: String): String =
    MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 255) }
internal data class PracticalProgress(val id: String, val mode: String, val memory: Fsrs6.Memory,
    val passed: Boolean)
internal data class PracticalDay(val date: String, val words: Int, val reading: Int, val listening: Int, val raw: Int)
internal data class PracticalSnapshot(val content: PracticalContent, val raw: List<JSONObject>,
    val feedback: List<SpeakingFeedback>, val progress: List<PracticalProgress>,
    val todayReviews: Map<String,Int>, val todayRaw: Int, val days: List<PracticalDay>) {
    fun state(id: String, mode: String): PracticalProgress? = progress.firstOrNull { it.id == id && it.mode == mode }
    fun due(id: String, mode: String): Boolean = state(id,mode)?.memory?.dueAt?.let { it <= System.currentTimeMillis() } ?: true
    fun feedbackFor(note: JSONObject): SpeakingFeedback? = feedback.firstOrNull { it.matches(note) }
    val dueWords: Int get() = content.words.count { word -> UnifiedVocabulary.modes(word).any { due(word.id,it) } }
}
internal fun practicalAudioChunks(text: String): List<String> {
    // Keep every character of the passage, and each TTS request below the web voice limit.
    val result = ArrayList<String>()
    var rest = text.trim()
    while (rest.length > 180) {
        val cut = rest.lastIndexOf(' ', 180).takeIf { it > 0 } ?: 180
        result.add(rest.substring(0,cut))
        rest = rest.substring(cut).trimStart()
    }
    if (rest.isNotBlank()) result.add(rest)
    return result
}
internal object PracticalStats {
    fun daily(events: List<JSONObject>, today: java.time.LocalDate): List<PracticalDay> {
        val grouped = events.filter { !it.optBoolean("deleted") }.distinctBy { it.optString("id") }
            .groupBy { OverviewStats.dateOf(it.optString("created_at")) }
        return (29 downTo 0).map { offset ->
            val day = today.minusDays(offset.toLong()).toString()
            val rows = grouped[day].orEmpty()
            fun count(skill: String) = rows.filter { it.optString("type") == "practical_review" && it.optString("skill") == skill }
                .map { it.optString("item_id") + "/" + it.optString("mode") }.distinct().size
            PracticalDay(day,count("vocabulary"),count("reading"),count("listening"),rows.count { it.optString("type") == "raw_note" })
        }
    }
    fun progress(events: List<JSONObject>): List<PracticalProgress> =
        events.filter { !it.optBoolean("deleted") && it.optString("type") == "practical_review" }
            .distinctBy { it.optString("id") }
            .groupBy { it.optString("item_id") to it.optString("mode") }.mapNotNull { (key,rows) ->
                var memory: Fsrs6.Memory? = null
                var passed = false
                for (row in rows.sortedBy { WeaknessIndex.eventMillis(it.optString("created_at")) }) {
                    val time = WeaknessIndex.eventMillis(row.optString("created_at"))
                    val baseline = if (row.optString("source") == "dictionary-study-baseline")
                        dictionaryStudyMemoryFromJson(row.optJSONObject("dictionary_memory_baseline")) else null
                    if (baseline != null) {
                        // A v1 snapshot has no event-by-event history. It replaces only older state.
                        if (memory == null || baseline.lastReview > memory.lastReview) {
                            memory = baseline
                            passed = false
                        }
                        continue
                    }
                    val grade = row.optInt("grade")
                    if (time <= 0 || grade !in 1..4) continue
                    memory = Fsrs6.review(memory,grade,time,row.optString("created_at").take(10))
                    passed = row.optBoolean("passed")
                }
                memory?.let { PracticalProgress(key.first,key.second,it,passed) }
            }
}
