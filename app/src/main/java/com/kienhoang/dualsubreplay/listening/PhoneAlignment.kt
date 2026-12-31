package com.kienhoang.dualsubreplay.listening

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/** Both sides use the same broad IPA. Keep the unmodified acoustic tokens separately.
 * Stress and length are not scored by this rough segment comparison. */
internal fun broadPhones(raw: String): String = raw.lowercase()
    .replace("ɹ", "r").replace("ɡ", "g").replace("ɚ", "ər").replace("ɝ", "ɜr")
    .replace("ʧ", "tʃ").replace("ʤ", "dʒ").replace("ɫ", "l")
    .filter { it.isLetter() && it !in "ˈˌːˑʰʷʲ" }

internal data class PhoneHint(val reference: String, val observed: String, val mark: Char)

/** Find word boundaries jointly, not by assuming equal durations. For each possible
 * boundary, use a multi-source edit-distance row over all preceding boundaries, trying
 * each dictionary variant. Unknown words may consume phones but never earn a match. */
internal fun alignPhones(words: List<List<String>>, decoded: String): List<PhoneHint> {
    val heard = broadPhones(decoded)
    if (words.size !in 1..80 || heard.length !in 1..500) return emptyList()
    val n = heard.length
    data class Edge(val start: Int, val reference: String, val edits: Int)
    val path = ArrayList<Array<Edge?>>()
    val inf = 1_000_000
    var costs = IntArray(n + 1) { if (it == 0) 0 else inf }
    for ((index, forms) in words.withIndex()) {
        val variants = forms.take(5).map(::broadPhones).filter { it.length in 1..48 }.distinct()
        val best = IntArray(n + 1) { inf }
        val edges = arrayOfNulls<Edge>(n + 1)
        for (ref in variants.ifEmpty { listOf("") }) {
            if (ref.isEmpty()) {
                for (end in 0..n) for (start in (end - 24).coerceAtLeast(0)..end) {
                    val cost = costs[start] + abs((end - start) - 3)
                    if (cost < best[end]) {
                        best[end] = cost
                        edges[end] = Edge(start, "", 0)
                    }
                }
                continue
            }
            var prev = costs.copyOf()
            var from = IntArray(n + 1) { it }
            if (index == 0) for (j in 1..n) { prev[j] = j * 10; from[j] = 0 }
            for (phone in ref) {
                val row = IntArray(n + 1)
                val origin = IntArray(n + 1)
                row[0] = prev[0] + 10
                for (j in 1..n) {
                    val pair = prev[j-1] + if (phone == heard[j-1]) 0 else 10
                    val skip = prev[j] + 10
                    val insert = row[j-1] + 10
                    row[j] = minOf(pair, skip, insert)
                    origin[j] = when (row[j]) {
                        pair -> from[j-1]
                        skip -> from[j]
                        else -> origin[j-1]
                    }
                }
                prev = row
                from = origin
            }
            for (j in 0..n) if (prev[j] < best[j]) {
                best[j] = prev[j]
                edges[j] = Edge(from[j], ref, (prev[j] - costs[from[j]]) / 10)
            }
        }
        path.add(edges)
        costs = best
    }
    var end = n
    return path.asReversed().map { row ->
        val edge = row[end] ?: return emptyList()
        val chunk = heard.substring(edge.start, end)
        end = edge.start
        val mark = when {
            edge.reference.isEmpty() -> '.'
            edge.edits == 0 -> '='
            edge.edits == 1 && edge.reference.length >= 3 && chunk.isNotEmpty() -> '+'
            else -> '?'
        }
        PhoneHint(edge.reference, chunk, mark)
    }.asReversed()
}

internal fun phoneReport(target: String, tokens: List<String>, lookup: (String) -> String?): JSONObject {
    val forms = readingToken.findAll(target).map { lookup(it.value).orEmpty().split(',') }.toList()
    val hints = alignPhones(forms, tokens.joinToString(""))
    require(hints.isNotEmpty()) { "没有识别到清晰音素" }
    return JSONObject().put("engine", "zipa-500k-v1").put("raw", tokens.joinToString(" "))
        .put("marks", hints.joinToString("") { it.mark.toString() })
        .put("reference", JSONArray(hints.map { it.reference }))
        .put("observed", JSONArray(hints.map { it.observed }))
}

internal fun JSONObject.localPhones(): JSONObject? = optJSONObject("local_phones")?.takeIf {
    it.optString("engine") == "zipa-500k-v1" && it.optString("hash").isNotEmpty() &&
        it.optString("hash") == optString("audio_sha256")
}
