package com.kienhoang.dualsubreplay.listening

internal data class PronunciationGridMove(val index: Int, val wordId: Int, val wrapped: Boolean)

/**
 * Advance through the displayed grid, not the set of unfinished words. A shortcut can supply
 * a predicate; ordinary navigation doesn't look at pronunciation or upload status.
 */
internal fun findPronunciationGridMove(
    visibleIds: List<Int>,
    selectedId: Int,
    wrap: Boolean,
    eligible: (Int) -> Boolean = { true },
): PronunciationGridMove? {
    val selectedIndex = visibleIds.indexOf(selectedId)
    // If sync archived the selected word, continue at its old place in stable ID order.
    val start = if (selectedIndex >= 0) selectedIndex + 1
        else visibleIds.indexOfFirst { it > selectedId }.takeIf { it >= 0 } ?: visibleIds.size
    for (index in start until visibleIds.size) {
        val id = visibleIds[index]
        if (id != selectedId && eligible(id)) return PronunciationGridMove(index, id, false)
    }
    if (wrap) {
        val end = if (selectedIndex >= 0) selectedIndex else start
        for (index in 0 until end) {
            val id = visibleIds[index]
            if (id != selectedId && eligible(id)) return PronunciationGridMove(index, id, true)
        }
    }
    return null
}
