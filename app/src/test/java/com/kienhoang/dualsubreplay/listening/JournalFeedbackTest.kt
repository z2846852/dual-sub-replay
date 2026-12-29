package com.kienhoang.dualsubreplay.listening

import com.kienhoang.dualsubreplay.assistant.AiSpanStyle
import org.junit.Assert.*
import org.junit.Test

class JournalFeedbackTest {
    @Test fun correctionLeadsWithSuggestionAndPreservesReason() {
        val parts = journalFeedback("I runned. → I **ran**. / I jogged. （run → ran → run）")
        assertEquals(listOf("推荐说法", "原表达", "原因"), parts.map { it.label })
        assertEquals("I ran.\nI jogged.", parts.first().body.text)
        assertEquals("I runned.", parts[1].body.text)
        assertEquals("run → ran → run", parts.last().body.text)
        val span = parts.first().body.spans.single()
        assertEquals(AiSpanStyle.BOLD, span.style)
        assertEquals("ran", parts.first().body.text.substring(span.start, span.end))
    }

    @Test fun plainNotesRemainSelectableWithoutMarkupCharacters() {
        val body = journalFeedback("用 `get up`，注意 **up**。").single().body
        assertEquals("用 get up，注意 up。", body.text)
        assertEquals(listOf(AiSpanStyle.CODE, AiSpanStyle.BOLD), body.spans.map { it.style })
        assertEquals("待确认", journalFeedback("待确认").single().body.text)
        assertEquals("原话 →", journalFeedback("原话 → ").single().body.text)
    }

    @Test fun explanationIsOptional() {
        assertEquals(2, journalFeedback("a → b").size)
        assertEquals("b（可选） c", journalFeedback("a → b（可选） c").first().body.text)
    }
}
