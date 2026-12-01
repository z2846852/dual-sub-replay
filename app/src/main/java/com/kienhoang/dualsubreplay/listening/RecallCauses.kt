package com.kienhoang.dualsubreplay.listening

import org.json.JSONArray
import org.json.JSONObject

/** Learner observations, not acoustic/semantic diagnoses inferred from the transcript. */
internal object RecallCauses {
    val labels = linkedMapOf(
        "not_heard" to "没听到",
        "sound_confusion" to "听不出区别",
        "unknown_meaning" to "不懂词义/搭配",
        "pronunciation" to "听得出但说不准",
        "memory" to "听懂但记不住",
        "retrieval" to "知道意思但想不起英文",
        "input_spelling" to "语音识别/拼写",
        "unsure" to "原因不确定",
    )
    fun tags(row: JSONObject): Set<String> {
        val a = row.optJSONArray("tags") ?: return emptySet()
        return (0 until a.length()).map { a.optString(it) }.filter { it in labels }.toSet()
    }
    fun latest(rows: List<JSONObject>): Map<String, Map<String, Set<String>>> {
        val ordered = rows.filter { !it.optBoolean("deleted") && it.optString("type") == "recall_diagnosis" }
            .sortedWith(compareBy<JSONObject> { WeaknessIndex.eventMillis(it.optString("created_at")) }
                .thenBy { it.optString("id") })
        val result = linkedMapOf<String, MutableMap<String, Set<String>>>()
        for (row in ordered) {
            val source = row.optString("source_event_id")
            if (source.isBlank()) continue
            result.getOrPut(source) { linkedMapOf() }[row.optString("target_key")] = tags(row)
        }
        return result
    }
    fun combined(scopes: Map<String, Set<String>>, key: String? = null): Set<String> =
        if (key == null) scopes.values.flatten().toSet() else scopes[""].orEmpty() + scopes[key].orEmpty()
    fun display(tags: Set<String>): String = labels.filterKeys { it in tags }.values.joinToString(" · ")
    fun changed(before: Set<String>, tag: String): Set<String> {
        require(tag in labels)
        return if (tag in before) before - tag else before + tag
    }
    fun targetLabel(key: WeaknessKey): String =
        key.expected.ifBlank { "（无）" } + " → " + key.observed.ifBlank { "（漏）" }
}
