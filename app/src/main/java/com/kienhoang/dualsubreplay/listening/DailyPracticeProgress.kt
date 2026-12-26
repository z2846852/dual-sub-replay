package com.kienhoang.dualsubreplay.listening

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime

/** Activity, not a score or an automatic judgement of proficiency. */
internal data class DailyPracticeDay(val date: LocalDate, val count: Int) {
    // A historical day records whether learning occurred. Do not reinterpret it when today's target changes.
    val completed: Boolean get() = count > 0
}

internal data class DailyPracticeProgress(
    val todayPracticeCount: Int,
    val targetCount: Int,
    val streakDays: Int,
    val last7Days: List<DailyPracticeDay>,
    val totalPracticeCount: Int,
) {
    val completed: Boolean get() = todayPracticeCount >= targetCount

    companion object {
        fun from(
            days: List<OverviewDay>,
            today: LocalDate = LocalDate.now(OverviewStats.learningZone),
            targetCount: Int = 10,
            pronunciationIds: Map<LocalDate, Set<String>> = emptyMap(),
        ): DailyPracticeProgress {
            val first = today.minusDays(365)
            val byDate = days.mapNotNull { row ->
                runCatching { LocalDate.parse(row.date) }.getOrNull()
                    ?.takeIf { it in first..today }?.let { it to row }
            }.toMap()
            // Count a distinct prompt, not each replay, retry, or each mode sharing one passage.
            fun count(date: LocalDate): Int {
                val day = byDate[date]
                val activities = day?.let {
                    val reviews = it.reviewActivityIds.map { id ->
                        if (id.startsWith("practical:") && (id.endsWith("/reading") || id.endsWith("/meaning_listening")))
                            id.substringBeforeLast('/') else id
                    }.toSet()
                    it.vocabularyIds.count(String::isNotBlank) +
                        (it.practicedIds + it.retestIds).count { key ->
                            key.substringBefore('/').isNotBlank() && key.substringAfter('/', "").isNotBlank()
                        } +
                        it.weaknessIds.count(String::isNotBlank) +
                        reviews.count { it.isNotBlank() && it != "word:" } + it.rawCount.coerceAtLeast(0)
                } ?: 0
                return activities + pronunciationIds[date].orEmpty().count(String::isNotBlank)
            }
            // Home covers a trailing 366-day window. Missing days cannot lengthen the streak.
            var cursor = if (count(today) > 0) today else today.minusDays(1)
            var streak = 0
            while (cursor >= first && count(cursor) > 0) {
                streak++
                cursor = cursor.minusDays(1)
            }
            val knownDates = (byDate.keys + pronunciationIds.keys.filter { it in first..today }).toSet()
            return DailyPracticeProgress(count(today), targetCount.coerceAtLeast(1), streak,
                (6 downTo 0).map { today.minusDays(it.toLong()).let { date -> DailyPracticeDay(date, count(date)) } },
                knownDates.sumOf(::count))
        }
    }
}

/** Snapshot metadata only. A locally kept or awaiting-review recording is genuine practice,
 * but never counts as passed pronunciation. No WAV reads, sync or automatic grading. */
internal object DailyPronunciationActivity {
    fun idsByDate(
        wordSnapshot: JSONObject,
        expressionSnapshot: JSONObject,
        now: Instant = Instant.now(),
    ): Map<LocalDate, Set<String>> {
        val output = mutableMapOf<LocalDate, MutableSet<String>>()
        val digest = Regex("[a-fA-F0-9]{64}")
        fun collect(root: JSONObject, expressions: Boolean) {
            val words = root.getJSONArray("words")
            for (i in 0 until words.length()) {
                val item = words.getJSONObject(i)
                val key = if (expressions) {
                    val id = item.optString("expression_id")
                    if (!id.matches(Regex("E[0-9]{6}"))) continue
                    "expression:$id"
                } else {
                    val id = item.optInt("word_id", 0)
                    if (id <= 0) continue
                    "word:$id"
                }
                val attempts = item.getJSONArray("attempts")
                val history = item.optJSONArray("practice_history") ?: JSONArray()
                for (attempt in listOf(attempts, history).flatMap { rows ->
                    (0 until rows.length()).map { rows.getJSONObject(it) }
                }) {
                    if (attempt.optBoolean("deleted") || attempt.optString("attempt_id").isBlank() ||
                        !digest.matches(attempt.optString("audio_sha256"))) continue
                    val stamp = runCatching { OffsetDateTime.parse(attempt.optString("created_at")).toInstant() }
                        .getOrNull()?.takeIf { it <= now } ?: continue
                    val date = stamp.atZone(OverviewStats.learningZone).toLocalDate()
                    output.getOrPut(date) { mutableSetOf() }.add(key)
                }
            }
        }
        collect(wordSnapshot, false)
        collect(expressionSnapshot, true)
        return output.mapValues { it.value.toSet() }
    }

    internal fun readCommittedSnapshot(dir: File): JSONObject {
        val base = File(dir, "state.json")
        val backup = File(dir, "state.json.bak")
        val source = if (backup.exists()) backup else base
        if (!source.exists()) {
            check(!File(dir, "state.json.new").exists()) { "发音练习记录正在首次保存，请稍后读取" }
            return JSONObject().put("words", JSONArray())
        }
        val root = try {
            JSONObject(source.readText(Charsets.UTF_8))
        } catch (missing: java.io.FileNotFoundException) {
            // A normal AtomicFile recovery may have just renamed .bak to base.
            if (source == backup && base.exists()) JSONObject(base.readText(Charsets.UTF_8)) else throw missing
        }
        require(root.optInt("schema_version") == 1) { "发音练习历史版本不兼容" }
        root.getJSONArray("words") // malformed data is not an empty history
        return root
    }

    fun read(context: Context): Map<LocalDate, Set<String>> {
        // Never open/migrate a recording store merely to display the goal or a reminder.
        // Read only committed AtomicFile data: ignore the uncommitted .new; legacy .bak
        // is authoritative while recovery is pending. Parse failures surface to the caller.
        return idsByDate(
            readCommittedSnapshot(File(context.noBackupFilesDir, "pronunciation-v1")),
            readCommittedSnapshot(File(context.noBackupFilesDir, "expression-pronunciation-v1")),
        )
    }
}
