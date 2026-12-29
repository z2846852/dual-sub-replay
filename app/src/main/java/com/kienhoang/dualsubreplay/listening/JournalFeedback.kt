package com.kienhoang.dualsubreplay.listening

import com.kienhoang.dualsubreplay.assistant.AiFormattedText
import com.kienhoang.dualsubreplay.assistant.formatAiReply

internal data class JournalFeedbackPart(val label: String, val body: AiFormattedText)

// Legacy correction notes contain one arrow with an optional explanation. A reason can
// itself contain arrows, e.g. a verb's tense progression. Never split the user's text.
internal fun journalFeedback(note: String): List<JournalFeedbackPart> {
    val arrow = note.indexOf(" → ")
    val right = note.substring(arrow.coerceAtLeast(0)).removePrefix(" → ").trim()
    if (arrow <= 0 || right.isEmpty()) return listOf(JournalFeedbackPart("", formatAiReply(note)))
    val reason = right.indexOf("（").takeIf { it > 0 && right.endsWith("）") } ?: right.length
    val suggested = right.take(reason).trim().replace(" / ", "\n")
    return buildList {
        add(JournalFeedbackPart("推荐说法", formatAiReply(suggested)))
        add(JournalFeedbackPart("原表达", formatAiReply(note.take(arrow))))
        if (reason < right.length) add(JournalFeedbackPart("原因", formatAiReply(right.substring(reason + 1, right.lastIndex))))
    }
}
