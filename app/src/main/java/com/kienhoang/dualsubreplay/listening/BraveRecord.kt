package com.kienhoang.dualsubreplay.listening

internal data class BraveRecord(val time: Long, val estimate: Int, val lower: Int?, val upper: Int?, val reliability: String) {
    companion object {
        const val MAX_WORD_FAMILIES = 28276
        val reliabilityValues = setOf("unknown", "passed", "flagged")
        fun parse(time: Long, estimate: String, lower: String, upper: String, reliability: String): BraveRecord? {
            val value = estimate.trim().toIntOrNull() ?: return null
            val lo = lower.trim().takeIf { it.isNotEmpty() }?.toIntOrNull()
            val hi = upper.trim().takeIf { it.isNotEmpty() }?.toIntOrNull()
            if (time <= 0 || value !in 0..MAX_WORD_FAMILIES || reliability !in reliabilityValues) return null
            if (lower.isNotBlank() || upper.isNotBlank()) {
                if (lo == null || hi == null || lo !in 0..value || hi !in value..MAX_WORD_FAMILIES) return null
            }
            return BraveRecord(time, value, lo, hi, reliability)
        }

        fun decode(raw: String): List<BraveRecord> = raw.lineSequence().mapNotNull { line ->
            val parts = line.split('|')
            if (parts.size != 5) null else parts[0].toLongOrNull()?.let { parse(it, parts[1], parts[2], parts[3], parts[4]) }
        }.sortedByDescending { it.time }.toList()

        fun encode(records: List<BraveRecord>): String = records.joinToString("\n") {
            listOf(it.time.toString(), it.estimate.toString(), it.lower?.toString().orEmpty(), it.upper?.toString().orEmpty(), it.reliability).joinToString("|")
        }

        fun latestUsable(records: List<BraveRecord>): BraveRecord? = records.filter { it.reliability != "flagged" }.maxByOrNull { it.time }
        fun nextMilestone(value: Int): Int? = listOf(1000, 2000, 3000, 4000, 5000, 6000, 8000, 10000, 15000, 20000, 25000).firstOrNull { it > value }
    }
}
