package com.kienhoang.dualsubreplay.listening

import java.util.Locale

/** A lookup is exact and local. Do not equate a single shared word with a whole sentence. */
internal fun exactPracticeMeaning(
    prompt: String,
    supplied: String?,
    starter: (String) -> String?,
    dictionary: (String) -> List<String>,
): String? {
    supplied?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    val key = prompt.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
    if (key.isEmpty()) return null
    starter(key)?.takeIf { it.isNotBlank() }?.let { return it }
    return dictionary(key).map(String::trim).filter(String::isNotEmpty).distinct()
        .takeIf { it.isNotEmpty() }?.joinToString("\n")
}
