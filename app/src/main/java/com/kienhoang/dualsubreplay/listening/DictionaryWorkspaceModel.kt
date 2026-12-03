package com.kienhoang.dualsubreplay.listening

internal data class WordTab(val id: String, val input: String, val query: String = "", val goalId: String = "", val scroll: Int = 0)
internal data class WordTabs(val tabs: List<WordTab> = emptyList(), val activeId: String = "") {
    val active: WordTab? get() = tabs.firstOrNull { it.id == activeId }
    fun open(tab: WordTab): WordTabs {
        require(tabs.none { it.id == tab.id })
        return WordTabs(tabs + tab, tab.id)
    }
    fun select(id: String): WordTabs = if (tabs.any { it.id == id }) copy(activeId = id) else this
    fun update(tab: WordTab): WordTabs = copy(tabs = tabs.map { if (it.id == tab.id) tab else it })
    fun close(ids: Set<String>, preferred: String = ""): WordTabs {
        val next = tabs.filterNot { it.id in ids }
        if (next.isEmpty()) return WordTabs()
        val oldIndex = tabs.indexOfFirst { it.id == activeId }
        val id = when {
            next.any { it.id == activeId } -> activeId
            next.any { it.id == preferred } -> preferred
            else -> next.getOrElse(oldIndex.coerceAtLeast(0)) { next.last() }.id
        }
        return WordTabs(next, id)
    }
    fun targets(id: String, action: String): Set<String> {
        val index = tabs.indexOfFirst { it.id == id }
        if (index < 0) return emptySet()
        return when (action) {
            "current" -> listOf(tabs[index])
            "left" -> tabs.take(index)
            "right" -> tabs.drop(index + 1)
            "others" -> tabs.filterNot { it.id == id }
            else -> emptyList()
        }.map { it.id }.toSet()
    }
}
internal fun orderedDictionaryGoals(existing: List<String>, available: List<String>): List<String> =
    (existing.filter { it in available } + available).distinct()
internal fun moveDictionaryGoal(order: List<String>, id: String, offset: Int): List<String> {
    val from = order.indexOf(id)
    if (from < 0 || from + offset !in order.indices) return order
    return order.toMutableList().apply { removeAt(from); add(from + offset, id) }
}
