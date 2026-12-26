package com.kienhoang.dualsubreplay.listening

import org.json.JSONObject
import java.time.LocalDate
import java.time.Instant
import java.time.ZoneId

internal data class OverviewDay(
    val date: String,
    val practicedIds: Set<String>,
    val independentChecks: Int,
    val independentPasses: Int,
    val weaknessIds: Set<String>,
    val retestIds: Set<String>,
    val rawCount: Int,
    val vocabularyIds: Set<String> = emptySet(),
    val reviewActivityIds: Set<String> = emptySet(),
    val videoMs: Long = 0L,
    val videoSessions: Int = 0,
) {
    // Each quadrant has its own unit; video uses watched minutes (round up for nonzero activity).
    fun calendarCounts(): List<Int> = listOf(vocabularyIds.size, practicedIds.size,
        weaknessIds.size + retestIds.size + rawCount + reviewActivityIds.size,
        if (videoMs > 0) ((videoMs - 1) / 60_000L + 1).coerceAtMost(Int.MAX_VALUE.toLong()).toInt() else 0)
    val accuracy: Int? get() = if (independentChecks == 0) null else independentPasses * 100 / independentChecks
}
internal data class OverviewMaterial(val pack: ListeningPack, val passed: Int)
internal data class EnglishOverviewData(
    val today: String,
    val days: List<OverviewDay>,
    val pendingUploads: Int,
    val pendingDeletes: Int,
    val syncedRecords: Int,
    val cachedPacks: Int,
    val cachedLines: Int,
    val manifestPacks: Int,
    val manifestLines: Int,
    val lastContentSync: Long,
    val lastHistorySync: Long,
    val historyFetchCount: Int,
    val rawNotes: Int,
    val observedWeaknesses: Int,
    val candidates: Int,
    val dueWeakness: Int,
    val doneWeakness: Int,
    val dueRetests: Int,
    val doneRetests: Int,
    val dueVocabulary: Int,
    val savedVocabulary: Int,
    val topWeaknesses: List<WeaknessItem>,
    val materials: List<OverviewMaterial>,
    val cause7: CauseDistribution = CauseDistribution(emptyMap(),0,0),
    val cause14: CauseDistribution = CauseDistribution(emptyMap(),0,0),
    val cause30: CauseDistribution = CauseDistribution(emptyMap(),0,0),
    val calendarDays: List<OverviewDay> = days,
)
internal object OverviewStats {
    val learningZone: ZoneId = ZoneId.of("Asia/Shanghai")
    fun dateOf(raw: String): String? = runCatching {
        java.time.OffsetDateTime.parse(raw).atZoneSameInstant(learningZone).toLocalDate().toString()
    }.getOrNull()
    fun daily(events: List<JSONObject>, today: LocalDate, count: Int): List<OverviewDay> {
        require(count in 1..366)
        val usable = events.filter { !it.optBoolean("deleted") }
            .distinctBy { it.optString("id") }
            .groupBy { dateOf(it.optString("created_at")) }
        return (count - 1 downTo 0).map { offset ->
            val date = today.minusDays(offset.toLong()).toString()
            val rows = usable[date].orEmpty()
            fun lineKey(e: JSONObject) = e.optString("dialogue_id") + "/" + e.optString("line_id")
            val checks = rows.filter { it.optString("type") == "recall_checked" &&
                !it.optBoolean("recognition_correction") &&
                it.optString("review_label") !in setOf("typo", "previously_excluded") &&
                !it.optBoolean("upload_excluded") }
            // Count at most one independently checked first attempt per sentence per day.
            val independent = checks.filter { it.optInt("attempt") == 1 && it.optInt("hint_level") == 0 }
                .groupBy { lineKey(it) }.values.mapNotNull { group ->
                    group.minByOrNull { WeaknessIndex.eventMillis(it.optString("created_at")) }
                }
            val practical = rows.filter { it.optString("type") == "practical_review" &&
                it.optString("source") != "dictionary-study-baseline" && it.optInt("grade") in 1..4 }
            fun itemKey(e: JSONObject) = e.optString("item_id").ifBlank { e.optString("id") }
            val vocab = practical.filter { it.optString("skill") == "vocabulary" &&
                it.optString("study_mode") != "review" && it.optString("knowledge_id").isBlank() }
            val review = practical.filter { it !in vocab }.map { "practical:" + itemKey(it) + "/" + it.optString("mode") } +
                rows.filter { it.optString("type") == "reviewed" }.map { "word:" + it.optString("word") }
            OverviewDay(date, checks.map { lineKey(it) }.toSet(),
                independent.size, independent.count { it.optBoolean("passed") },
                rows.filter { it.optString("type") == "knowledge_review" }
                    .map { it.optString("knowledge_id") }.filter { it.isNotBlank() }.toSet(),
                rows.filter { it.optString("type") == "recall_retention" }.map { lineKey(it) }.toSet(),
                rows.count { it.optString("type") == "raw_note" },
                vocabularyIds = (vocab + rows.filter { it.optString("type") == "core360_follow" })
                    .map(::itemKey).filter { it.isNotBlank() }.toSet(),
                reviewActivityIds = review.filter { it.isNotBlank() }.toSet())
        }
    }
}

/** Use actual credited video time, not app opens or seek events. The video repository uses device-local dates. */
internal fun List<OverviewDay>.withVideoActivity(days: List<com.kienhoang.dualsubreplay.data.ImmersionDay>): List<OverviewDay> {
    val english = days.filter { it.language.substringBefore('-').substringBefore('_').equals("en", ignoreCase = true) }.groupBy { it.day.toString() }
    return map { day ->
        val rows = english[day.date].orEmpty()
        day.copy(videoMs = rows.sumOf { it.ms.coerceAtLeast(0L) }, videoSessions = rows.sumOf { it.videos.coerceAtLeast(0) })
    }
}
internal fun videoStudyTime(ms: Long): String = when {
    ms <= 0 -> "0 分钟"
    ms < 60_000 -> (ms / 1000).coerceAtLeast(1).toString() + " 秒"
    else -> (ms / 60_000).toString() + " 分钟"
}
