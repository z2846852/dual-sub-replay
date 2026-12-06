package com.kienhoang.dualsubreplay.listening

import org.json.JSONArray
import org.json.JSONObject

/** Standard sense cards share exactly the item ID of existing dictionary quiz events. */
internal fun dictionaryStudyItemId(cardId: String): String =
    "dict-" + practicalDigest(cardId.removePrefix("sense:")).take(32)

internal fun dictionaryStudyMemoryJson(memory: Fsrs6.Memory): JSONObject =
    JSONObject().put("d", memory.difficulty).put("s", memory.stabilityDays)
        .put("last", memory.lastReview).put("due", memory.dueAt).put("reviews", memory.reviews)
        .put("days", JSONArray(memory.successfulDays.toList()))

internal fun dictionaryStudyMemoryFromJson(j: JSONObject?): Fsrs6.Memory? = runCatching {
    if (j == null) return@runCatching null
    val days = j.getJSONArray("days")
    Fsrs6.Memory(j.getDouble("d"), j.getDouble("s"), j.getLong("last"), j.getLong("due"),
        j.getInt("reviews"), (0 until days.length()).map { days.getString(it) }.toSet())
        .takeIf { it.difficulty in 1.0..10.0 && it.stabilityDays > 0 && it.stabilityDays.isFinite() &&
            it.lastReview > 0 && it.dueAt >= it.lastReview && it.reviews > 0 }
}.getOrNull()
