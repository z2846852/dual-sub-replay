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
) {
    fun calendarCounts(): List<Int> = listOf(practicedIds.size, weaknessIds.size, retestIds.size, rawCount)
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
    fun dateOf(raw: String): String? = runCatching {
        java.time.OffsetDateTime.parse(raw).atZoneSameInstant(ZoneId.of("Asia/Shanghai")).toLocalDate().toString()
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
            OverviewDay(date, checks.map { lineKey(it) }.toSet(),
                independent.size, independent.count { it.optBoolean("passed") },
                rows.filter { it.optString("type") == "knowledge_review" }
                    .map { it.optString("knowledge_id") }.filter { it.isNotBlank() }.toSet(),
                rows.filter { it.optString("type") == "recall_retention" }.map { lineKey(it) }.toSet(),
                rows.count { it.optString("type") == "raw_note" })
        }
    }
}
