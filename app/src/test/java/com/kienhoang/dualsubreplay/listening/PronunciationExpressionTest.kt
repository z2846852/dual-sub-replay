package com.kienhoang.dualsubreplay.listening

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class PronunciationExpressionTest {
    @Test fun sharedExpressionNumberIsIndependentOfType() {
        assertEquals(51, ExpressionPrompt("E000051", "phrase", "test phrase").number)
        assertEquals(52, ExpressionPrompt("E000052", "sentence", "Test sentence.").number)
        for (id in listOf("51", "E51", "E000000", "E0000001", "e000001")) {
            assertTrue(runCatching { expressionNumber(id) }.isFailure)
        }
        assertTrue(runCatching { ExpressionPrompt("E000053", "word", "invalid") }.isFailure)
        assertTrue(runCatching { ExpressionPrompt("E000053", "phrase", "invalid", listOf(1, 1)) }.isFailure)
    }

    @Test fun longerExpressionWavDoesNotChangeWordDurationLimit() {
        val pcm = SAMPLE_RATE * 9 * 2
        val bytes = ByteBuffer.allocate(44 + pcm).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(36 + pcm).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(1).putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2)
            .putShort(2).putShort(16).put("data".toByteArray()).putInt(pcm).array()
        assertFalse(validPronunciationWav(bytes))
        assertTrue(validPronunciationWav(bytes, EXPRESSION_RECORD_SECONDS))
    }
}
