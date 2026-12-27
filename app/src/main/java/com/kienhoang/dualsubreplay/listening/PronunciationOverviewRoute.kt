package com.kienhoang.dualsubreplay.listening

import kotlin.random.Random

internal data class OverviewViewport(val key: String?, val index: Int, val offset: Int)

/** Index uses the block layout actually on screen (e.g. a grid row); an optional filter block is not a result. */
internal fun restoreOverviewIndex(saved: OverviewViewport, lineKeys: List<String>, prefix: Int): Int? {
    if (lineKeys.isEmpty()) return null
    val found = saved.key?.let { lineKeys.indexOf(it) } ?: -1
    return if (found >= 0) found + prefix else (saved.index + prefix).coerceIn(0, lineKeys.lastIndex + prefix)
}

/** A new shuffle only happens on explicit entry. A tapped prompt must lead the shuffled round. */
internal fun <T> overviewSessionOrder(rows: List<T>, shuffle: Boolean, picked: T?, random: Random = Random.Default): List<T> =
    when {
        !shuffle -> rows
        picked == null || picked !in rows -> rows.shuffled(random)
        else -> listOf(picked) + rows.filterNot { it == picked }.shuffled(random)
    }
