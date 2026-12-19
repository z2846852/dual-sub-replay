package com.kienhoang.dualsubreplay.ui

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveBilingualTranslationBufferTest {
    @Test
    fun findsABoundaryAndKeepsANonemptyRecentTail() {
        val input = "你看这里。这个是最近的一段测试内容。再来一句。"
        val offset = liveTranslationTailStart(input, 17)
        assertTrue(offset > 0)
        assertTrue(input.substring(offset).endsWith("再来一句。"))
        assertTrue(input.substring(offset).length <= 17)
    }

    @Test
    fun compactionIsAllowedOnlyAfterCommitAtTheEnd() {
        val input = "甲".repeat(LIVE_EDITOR_HIGH_WATER + 35)
        val composing = TextFieldValue(input, TextRange(input.length), TextRange(input.length - 3, input.length))
        val selection = TextFieldValue(input, TextRange(9, 11))
        val cursor = TextFieldValue(input, TextRange(6))
        assertEquals(composing, trimLiveTranslationEditor(composing))
        assertEquals(selection, trimLiveTranslationEditor(selection))
        assertEquals(cursor, trimLiveTranslationEditor(cursor))
        val safe = trimLiveTranslationEditor(TextFieldValue(input, TextRange(input.length)))
        assertEquals(input.takeLast(LIVE_EDITOR_TAIL), safe.text)
        assertEquals(TextRange(safe.text.length), safe.selection)
    }

    @Test
    fun neverCutsAnAstralCharacterInHalf() {
        val input = "甲".repeat(7) + "🎈" + "乙".repeat(16)
        val pieces = liveTranslationSegments(input, 8)
        assertEquals(input, pieces.joinToString(""))
        assertTrue(pieces.all { it.length <= 8 })
        assertFalse(pieces.any { Character.isLowSurrogate(it.first()) || Character.isHighSurrogate(it.last()) })
        val start = liveTranslationTailStart(input, input.length - 8)
        assertEquals(9, start)
    }

    @Test
    fun settledBlocksStayIdenticalOnTailAppend() {
        val input = "one two three. 中文完整的一句话。".repeat(110)
        val first = liveTranslationSegments(input)
        val next = liveTranslationSegments("$input 这一句是新讲的。")
        assertTrue(first.size > 2)
        assertEquals(first.dropLast(1), next.take(first.size - 1))
        assertTrue(next.last().endsWith("这一句是新讲的。"))
    }
}
