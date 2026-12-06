package com.kienhoang.dualsubreplay.listening

internal data class WordTab(val id: String, val input: String, val query: String = "", val goalId: String = "", val scroll: Int = 0, val practice: DictionaryPractice? = null, val studyMode: String = "")
internal data class WordTabs(val tabs: List<WordTab> = emptyList(), val activeId: String = "") {
    val active: WordTab? get() = tabs.firstOrNull { it.id == activeId }
    fun open(tab: WordTab): WordTabs {
        require(tabs.none { it.id == tab.id })
        return WordTabs(tabs + tab, tab.id)
    }
    fun openExternalWord(tab: WordTab): WordTabs {
        val matching = tabs.lastOrNull { it.goalId.isBlank() && it.query == tab.query }
        return if (matching == null) open(tab) else select(matching.id)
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

/** Uncalibrated practice, never a formal vocabulary-size estimate. */
internal data class DictionaryPractice(
    val id: String, val version: String, val word: String, val entryId: String, val senseId: String,
    val options: List<String>, val correct: Int, val confidence: String = "",
    val selected: Int = -1, val assisted: Boolean = false, val result: String = "",
) {
    val definition: String get() = options[correct]
    val complete: Boolean get() = result.isNotBlank()
    fun finish(selection: Int, certain: Boolean, blocked: Boolean = false): DictionaryPractice {
        if (complete) return this
        val status = when {
            blocked -> "blocked"
            selection != correct -> "unknown"
            assisted -> "assisted"
            confidence != "know" || !certain -> "partial"
            else -> "independent"
        }
        return copy(selected = selection, result = status)
    }
    val grade: Int? get() = when (result) {
        "independent" -> 3
        "unknown", "partial", "assisted" -> 1
        else -> null
    }
}
internal fun dictionaryPractice(snapshot: DictionarySnapshot, word: String): DictionaryPractice? {
    val entry = snapshot.lookup(word).firstOrNull() ?: return null
    val sense = entry.senses.firstOrNull() ?: return null
    // Unreviewed distractors are practice only. Prefer similar part of speech and similar length.
    val distractors = snapshot.entries.asSequence().filter { it.word != entry.word && it.pos == entry.pos }
        .flatMap { it.senses.asSequence() }.map { it.definition.trim() }
        .filter { it.isNotBlank() && !it.equals(sense.definition.trim(), true) &&
            it.length in (sense.definition.length / 2).coerceAtLeast(5)..(sense.definition.length * 2 + 10) }
        .distinctBy { it.lowercase(java.util.Locale.ROOT) }.take(600).toList().shuffled().take(3)
    if (distractors.size != 3) return null
    val options = (distractors + sense.definition).shuffled()
    return DictionaryPractice(java.util.UUID.randomUUID().toString(), snapshot.version, entry.word,
        entry.id, sense.id, options, options.indexOf(sense.definition))
}
