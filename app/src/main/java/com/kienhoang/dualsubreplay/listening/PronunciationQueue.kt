package com.kienhoang.dualsubreplay.listening

import org.json.JSONObject
import kotlin.random.Random

internal enum class PronunciationOverviewSort(val label: String) {
    MIXED("词句穿插"), NUMBER("编号"), LOW_SCORE("低分优先"), UNRECORDED("未录优先"), ATTENTION("待办优先"),
}

internal enum class PronunciationWorkQueue(val label: String) {
    RETRY("有错"), NEW("未录"), UPLOAD("待上传"), CHECK_SCORE("待查评分"), SCORED("已评分"),
}

/** Visibility preferences; neither checking a box nor receiving a score changes pool membership. */
internal data class PronunciationQueueOptions(
    val excludeCompleted: Boolean = true,
    val excludeDeferred: Boolean = true,
    val queues: Set<PronunciationWorkQueue> = emptySet(),
)

private const val COMPLETED = "已完成"
private const val DEFERRED = "已放弃"
private val judgedStages = setOf("green", "assisted", "yellow", "red")

internal data class PronunciationOverviewRow(
    val key: PronunciationPromptKey, val text: String, val stage: String,
    val score: Int?, val membership: String = "", val hasRecording: Boolean = false,
    val retest: Boolean = false, val needsScoreCheck: Boolean = stage == "pending",
    val marks: String = "", val recordedMode: String = "", val cause: String = "",
) {
    val unrecorded: Boolean get() = !hasRecording
    private val stateLabel: String get() = if (stage == "pending") "待查评分" else pronunciationStageLabel(stage)
    val group: String get() = when {
        membership.isEmpty() -> stateLabel
        retest -> "$membership · 复测" + stateLabel
        else -> membership
    }

    // Keep a handful of recent results visible ahead of hundreds of untouched prompts.
    internal val attentionOrder: Int get() = when {
        membership.isNotEmpty() -> 6
        stage == "red" -> 0
        stage == "yellow" -> 1
        stage == "recorded" -> 2
        needsScoreCheck -> 3
        unrecorded -> 4
        else -> 5
    }

    fun matchesQueue(queue: PronunciationWorkQueue): Boolean = when (queue) {
        // A trusted categorical judgement is useful even on old assessments without a numeric score.
        PronunciationWorkQueue.RETRY -> stage == "yellow" || stage == "red"
        PronunciationWorkQueue.NEW -> unrecorded
        PronunciationWorkQueue.UPLOAD -> stage == "recorded"
        PronunciationWorkQueue.CHECK_SCORE -> needsScoreCheck
        PronunciationWorkQueue.SCORED -> stage in judgedStages
    }

    internal fun matches(options: PronunciationQueueOptions): Boolean =
        !(options.excludeCompleted && membership == COMPLETED || options.excludeDeferred && membership == DEFERRED) &&
            (options.queues.isEmpty() || options.queues.any(::matchesQueue))
}

/** Latest *eligible* attempt (including an archived word's newer retest); never resurrect an old
 * grade, count intentionally withheld audio as awaiting upload, or infer that GitHub has a result. */
internal fun JSONObject.pronunciationOverviewRows(expression: Boolean): List<PronunciationOverviewRow> {
    val uploaded = batches().asSequence().filter { it.optBoolean("uploaded") }
        .map { it.optString("batch_id") }.filter { it.isNotBlank() }.toHashSet()
    return words().map { entry ->
        val attempts = entry.attempts()
        val attempt = attempts.lastOrNull { !it.withheld() } ?: attempts.lastOrNull()
        val result = attempt?.optJSONObject("result")
        val status = pronunciationAttemptStatus(attempt, uploaded::contains)
        val stage = pronunciationStage(status, result)
        PronunciationOverviewRow(
            PronunciationPromptKey(expression, entry.wordId()), entry.wordText(), stage,
            result?.numericPronunciationScore()?.takeIf { stage in judgedStages },
            when { entry.completed() -> COMPLETED; entry.deferred() -> DEFERRED; else -> "" },
            marks = if (expression || attempt?.localPhones() != null)
                attempt?.wordSignals(entry.wordText(), expression)?.display().orEmpty() else "",
            recordedMode = attempt?.reviewModeLabel().orEmpty(),
            cause = attempt?.effectiveCause()?.takeUnless { it == ReadingCause.CLEAR }?.label.orEmpty(),
            hasRecording = attempts.isNotEmpty(), retest = attempt?.optBoolean("retest") == true,
            needsScoreCheck = attempt != null && !attempt.withheld() && attempt.optString("batch_id") in uploaded &&
                entry.needsPronunciationScorePull(attempt, expression),
        )
    }
}

private val byNumber = compareBy<PronunciationOverviewRow> { it.key.expression }.thenBy { it.key.number }
private val questionNumber = Regex("""(e)?([0-9]+)""", RegexOption.IGNORE_CASE)

internal fun filterAndSortOverview(
    rows: List<PronunciationOverviewRow>, query: String, options: PronunciationQueueOptions,
    sort: PronunciationOverviewSort,
): List<PronunciationOverviewRow> {
    val q = query.trim().removePrefix("#").trim()
    val id = questionNumber.matchEntire(q)
    val number = id?.groupValues?.get(2)?.toIntOrNull()
    val expression = id?.groupValues?.get(1)?.isNotEmpty() == true
    val order = when (sort) {
        PronunciationOverviewSort.NUMBER, PronunciationOverviewSort.MIXED -> byNumber
        PronunciationOverviewSort.ATTENTION -> compareBy<PronunciationOverviewRow> { it.attentionOrder }.then(byNumber)
        PronunciationOverviewSort.LOW_SCORE -> compareBy<PronunciationOverviewRow> { it.score ?: Int.MAX_VALUE }.then(byNumber)
        PronunciationOverviewSort.UNRECORDED -> compareByDescending<PronunciationOverviewRow> { it.unrecorded }.then(byNumber)
    }
    val sorted = rows.filter { row ->
        row.matches(options) && when {
            id != null -> row.key.number == number && row.key.expression == expression
            else -> row.text.contains(q, ignoreCase = true)
        }
    }.sortedWith(order)
    return if (sort == PronunciationOverviewSort.MIXED) weavePrompts(sorted) else sorted
}

/** Spread the smaller set throughout this filtered round, preserving order within each bank. */
internal fun weavePrompts(rows: List<PronunciationOverviewRow>): List<PronunciationOverviewRow> {
    val (expressions, words) = rows.partition { it.key.expression }
    if (words.isEmpty() || expressions.isEmpty()) return rows
    val (frequent, sparse) = if (words.size >= expressions.size) words to expressions else expressions to words
    return buildList(rows.size) {
        var at = 0
        sparse.forEachIndexed { i, item ->
            // One of each near the start, then regular intervals, even for 360 words and 5 sentences.
            val until = 1 + (i.toLong() * frequent.size / sparse.size).toInt()
            while (at < until) add(frequent[at++])
            add(item)
        }
        addAll(frequent.subList(at, frequent.size))
    }
}

/** Exact exceptions behind the archive controls, for a count or a deliberate peek. These are
 * not added to the active queue. Input already reflects corpus, search and display order. */
internal fun hiddenPronunciationWork(
    rows: List<PronunciationOverviewRow>, options: PronunciationQueueOptions,
): List<PronunciationOverviewRow> {
    val withoutExclusions = options.copy(excludeCompleted = false, excludeDeferred = false)
    return rows.filter { row ->
        !row.matches(options) && row.matches(withoutExclusions) &&
            (row.matchesQueue(PronunciationWorkQueue.UPLOAD) || row.matchesQueue(PronunciationWorkQueue.CHECK_SCORE) ||
                (row.retest && row.matchesQueue(PronunciationWorkQueue.RETRY)))
    }
}

internal enum class PronunciationJump { NEXT, PREVIOUS, NEXT_PRACTICE, NEXT_UNRECORDED, RANDOM }

/** Traverse the caller's displayed order (including its group/scope/search/sort). Never clear a
 * filter, resurrect a hidden row, or choose the currently displayed prompt as its own successor. */
internal fun nextPronunciationPrompt(
    rows: List<PronunciationOverviewRow>, anchor: PronunciationPromptKey?, jump: PronunciationJump,
    random: Random = Random.Default,
): PronunciationPromptKey? {
    if (rows.isEmpty()) return null
    if (jump == PronunciationJump.RANDOM) return rows.filter { it.key != anchor }.randomOrNull(random)?.key
    val step = if (jump == PronunciationJump.PREVIOUS) -1 else 1
    val index = rows.indexOfFirst { it.key == anchor }.let { if (it < 0 && step < 0) 0 else it }
    for (offset in 1..rows.size) {
        val row = rows[(index + offset * step).mod(rows.size)]
        if (row.key == anchor) continue
        val eligible = when (jump) {
            PronunciationJump.NEXT_UNRECORDED -> row.membership.isEmpty() && row.unrecorded
            PronunciationJump.NEXT_PRACTICE -> row.membership.isEmpty() &&
                (row.unrecorded || row.matchesQueue(PronunciationWorkQueue.RETRY))
            else -> true
        }
        if (eligible) return row.key
    }
    return null
}

internal fun nextOverviewUnrecorded(rows: List<PronunciationOverviewRow>, anchor: PronunciationPromptKey?) =
    nextPronunciationPrompt(rows, anchor, PronunciationJump.NEXT_UNRECORDED)

internal fun nextOverviewPractice(rows: List<PronunciationOverviewRow>, anchor: PronunciationPromptKey?) =
    nextPronunciationPrompt(rows, anchor, PronunciationJump.NEXT_PRACTICE)
