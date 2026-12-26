package com.kienhoang.dualsubreplay.listening

import org.json.JSONArray
import org.json.JSONObject
import java.time.OffsetDateTime
import java.time.ZoneId

internal val PERSONAL_MATERIAL_KINDS = setOf(
    "personal_drill", "errorbook", "prediction", "expression_drill", "pronunciation_drill", "personal_story",
)
internal fun materialKindLabel(kind: String): String = when (kind) {
    "errorbook" -> "真实错题集"
    "prediction" -> "预测测试（待验证）"
    "expression_drill" -> "表达专项"
    "pronunciation_drill" -> "弱读连读专项"
    "personal_story" -> "个性化故事"
    else -> "个人专项"
}
internal data class WeaknessKey(val type: String, val expected: String, val observed: String) {
    val id: String get() = listOf(type, expected, observed).joinToString("|") {
        it.length.toString() + ":" + it
    }
    val label: String get() = when (type) {
        "replace" -> "错词"
        "missing" -> "漏词"
        "extra" -> "多词"
        "sentence" -> "错句"
        "expression" -> "表达"
        "weak_read" -> "弱读候选"
        "linking" -> "连读候选"
        "spelling" -> "拼写"
        else -> "待确认"
    }
}
internal data class WeaknessExample(
    val pack: ListeningPack, val index: Int,
) {
    val line: ListeningLine get() = pack.lines[index]
    val key: String get() = pack.id + "/" + line.id
}
internal data class WeaknessEvidence(
    val id: String, val date: String, val reference: String, val answer: String,
    val lineKey: String, val inferredReference: Boolean,
    val causes: Set<String> = emptySet(),
)
internal data class WeaknessItem(
    val key: WeaknessKey,
    val evidence: List<WeaknessEvidence>,
    val examples: List<WeaknessExample>,
    val note: String = "",
    val suggested: Boolean = false,
    val prompt: String = "",
    val memory: Fsrs6.Memory? = null,
    val adaptiveProgress: Map<String,Fsrs6.Memory> = emptyMap(),
) {
    val reviewable: Boolean get() = !inputOnly && AdaptivePlanner.weaknessTasks(this).isNotEmpty()
    val lastError: String get() = evidence.maxOfOrNull { it.date }.orEmpty()
    fun taskDue(task:AdaptiveTask):Boolean {
        val state=adaptiveProgress[task.id] ?: return true
        return state.dueAt<=System.currentTimeMillis() ||
            trainingEvidence.any { WeaknessIndex.eventMillis(it.date)>state.lastReview }
    }
    val due: Boolean get() {
        if(inputOnly) return false
        val tasks=AdaptivePlanner.weaknessTasks(this)
        return tasks.any(::taskDue)
    }
}
internal data class WeaknessLibrary(
    val items: List<WeaknessItem>,
    val rawNotes: List<JSONObject>,
    val missingReferences: Int,
)
internal object WeaknessIndex {
    fun eventMillis(date: String): Long =
        runCatching { OffsetDateTime.parse(date).toInstant().toEpochMilli() }.getOrDefault(0L)

    fun differences(reference: String, answer: String, optional: Boolean = false): List<WeaknessKey> {
        val expected = ListeningRecallCheck.answerKey(reference)
        val observed = ListeningRecallCheck.answerKey(answer)
        if (expected.isBlank() || observed.isBlank()) return emptyList()
        return ListeningRecallCheck.compare(expected, observed, optional).words
            .filter { !it.matches && !it.optionalOmission }
            .map {
                val a = it.expected.orEmpty()
                val b = it.actual.orEmpty()
                WeaknessKey(if (a.isBlank()) "extra" else if (b.isBlank()) "missing" else "replace", a, b)
            }.distinct()
    }

    fun build(events: List<JSONObject>, packs: List<ListeningPack>, findings: JSONArray): WeaknessLibrary {
        val examples = packs.flatMap { pack -> pack.lines.indices.map { WeaknessExample(pack, it) } }
        val byLine = examples.associateBy { it.key }
        val tokens = HashMap<String, MutableList<WeaknessExample>>()
        val normalizedLines = HashMap<String, String>()
        // Build once; phrase lookup need not repeatedly normalize the same long-corpus sentence.
        for (example in examples) {
            val normalized = ListeningRecallCheck.answerKey(example.line.en)
            normalizedLines[example.key] = normalized
            normalized.split(" ").filter { it.isNotBlank() }
                .distinct().forEach { tokens.getOrPut(it) { ArrayList() }.add(example) }
        }
        val evidence = LinkedHashMap<WeaknessKey, MutableList<WeaknessEvidence>>()
        val active = events.filter { !it.optBoolean("deleted") }.distinctBy { it.optString("id") }
        val diagnosis = RecallCauses.latest(active)
        val attempts = active.filter { it.optString("type") == "recall_checked" }
            .sortedBy { eventMillis(it.optString("created_at")) }
        val prior = HashMap<String, JSONObject>()
        var missing = 0
        val encountered = attempts.map { it.optString("dialogue_id") + "/" + it.optString("line_id") }.toSet()
        for (event in attempts) {
            val lineKey = event.optString("dialogue_id") + "/" + event.optString("line_id")
            val previous = prior.put(event.optString("device_id") + "/" + lineKey, event)
            if (event.optBoolean("passed") || event.optBoolean("recognition_correction") ||
                event.optString("review_label") in setOf("typo", "previously_excluded") ||
                event.optBoolean("upload_excluded")
            ) continue
            val answer = event.optString("checked_input")
            val savedRef = event.optString("reference")
            val line = byLine[lineKey]
            val reference = savedRef.ifBlank { line?.line?.en.orEmpty() }
            if (reference.isBlank()) { missing++; continue }
            val scopes = diagnosis[event.optString("id")].orEmpty()
            val keys = if(answer.isBlank()) listOf(WeaknessKey("sentence",ListeningRecallCheck.answerKey(reference),""))
                else differences(reference, answer, line?.pack?.kind == SITCOM_PACK_KIND)
            if (keys.isEmpty()) continue
            if (scopes.values.none { it.isNotEmpty() } && previous != null && !previous.optBoolean("passed") &&
                previous.optString("review_label").isBlank() && !previous.optBoolean("recognition_correction") &&
                previous.optInt("hint_level") == event.optInt("hint_level") &&
                ListeningRecallCheck.answerKey(previous.optString("checked_input")) ==
                    ListeningRecallCheck.answerKey(answer) &&
                ListeningSyncPolicy.rapidRepeat(previous.optString("created_at"), event.optString("created_at"))
            ) continue
            val proof = WeaknessEvidence(event.optString("id"), event.optString("created_at"), reference,
                answer, lineKey, savedRef.isBlank())
            for (key in keys) evidence.getOrPut(key) { ArrayList() }.add(
                proof.copy(causes=RecallCauses.combined(scopes,key.id)))
            if (keys.size > 1) evidence.getOrPut(WeaknessKey("sentence",
                ListeningRecallCheck.answerKey(reference), ListeningRecallCheck.answerKey(answer))) { ArrayList() }.add(
                    proof.copy(causes=RecallCauses.combined(scopes)))
        }
        // Curated records without an automatic event are kept as independent evidence.
        val seenIds = active.map { it.optString("id") }.toSet()
        for (event in active.filter { it.optString("type") == "recall_insight" }) {
            if (event.optString("category") == "transcription" ||
                event.optString("source_event_id") in seenIds) continue
            val ref = event.optString("expected")
            val answer = event.optString("observed")
            val lineKey = event.optString("dialogue_id") + "/" + event.optString("line_id")
            val selected = ListeningRecallCheck.answerKey(event.optString("selected_error"))
            for (key in differences(ref, answer).filter { selected.isBlank() || it.expected == selected }) {
                val rows = evidence.getOrPut(key) { ArrayList() }
                if (rows.any { it.lineKey == lineKey && ListeningRecallCheck.answerKey(it.answer) ==
                        ListeningRecallCheck.answerKey(answer) }) continue
                rows.add(WeaknessEvidence(event.optString("id"), event.optString("created_at"), ref, answer, lineKey, false))
            }
        }
        val notes = HashMap<WeaknessKey, JSONObject>()
        for (i in 0 until findings.length()) {
            val f = findings.optJSONObject(i) ?: continue
            val type = f.optString("type")
            val expected = ListeningRecallCheck.answerKey(f.optString("expected"))
            val observed = ListeningRecallCheck.answerKey(f.optString("observed"))
            if (type !in setOf("replace","missing","extra","expression","weak_read","linking","spelling") ||
                (expected.isBlank() && observed.isBlank())) continue
            val key = WeaknessKey(type, expected, observed)
            notes[key] = f
            evidence.getOrPut(key) { ArrayList() }
        }
        val reviews = active.filter { it.optString("type") == "knowledge_review" }
            .groupBy { it.optString("knowledge_id") }
        val adaptive = active.filter { it.optString("type")=="practical_review" && it.optString("knowledge_id").isNotBlank() }
            .groupBy { it.optString("knowledge_id") }
            .mapValues { (_,rows) -> PracticalStats.progress(rows).associate { it.id to it.memory } }
        val items = evidence.map { (key, rows) ->
            val note = notes[key]
            val target = key.expected
            val original = rows.mapNotNull { byLine[it.lineKey] }.distinctBy { it.key }
            // First-token inverted index keeps a phrase lookup bounded to relevant sentences.
            // Match the complete normalized token sequence; no substring matches (e.g. "of" in "office").
            val first = target.substringBefore(' ')
            val candidates = if (first.isBlank()) emptyList() else tokens[first].orEmpty().filter { example ->
                !target.contains(" ") || (" " + normalizedLines[example.key].orEmpty() + " ").contains(" $target ")
            }
            val related = (candidates.filter { it.key !in encountered }.take(12) + original +
                candidates.take(12)).distinctBy { it.key }.take(24)
            val memory = reviews[key.id].orEmpty().sortedBy { eventMillis(it.optString("created_at")) }
                .fold<JSONObject, Fsrs6.Memory?>(null) { state, event ->
                    val time = eventMillis(event.optString("created_at"))
                    val grade = event.optInt("grade")
                    if (time <= 0 || grade !in 1..4) state else Fsrs6.review(
                        state, grade, time, event.optString("created_at").take(10))
                }
            WeaknessItem(key, rows.sortedByDescending { it.date }, related,
                note?.optString("note").orEmpty(), rows.isEmpty(), note?.optString("prompt_zh").orEmpty(), memory,
                adaptive[key.id].orEmpty())
        }.sortedWith(weaknessTrainingOrder)
        return WeaknessLibrary(items, active.filter { it.optString("type") == "raw_note" }
            .sortedByDescending { it.optString("created_at") }, missing)
    }
}
