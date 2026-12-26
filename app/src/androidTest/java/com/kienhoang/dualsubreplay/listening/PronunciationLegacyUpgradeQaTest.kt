package com.kienhoang.dualsubreplay.listening

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/**
 * Independent fixture for the previous expression-version's multiple-unsent-attempt behavior.
 * No microphone, production preferences, private GitHub or actual recordings are used.
 */
class PronunciationLegacyUpgradeQaTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun wav(): ByteArray = ByteBuffer.allocate(8044).order(ByteOrder.LITTLE_ENDIAN)
        .put("RIFF".toByteArray()).putInt(8036).put("WAVEfmt ".toByteArray())
        .putInt(16).putShort(1).putShort(1).putInt(16000).putInt(32000)
        .putShort(2).putShort(16).put("data".toByteArray()).putInt(8000)
        .apply { repeat(4000) { putShort(if (it % 16 < 8) 1600.toShort() else (-1600).toShort()) } }.array()

    @Test fun oldDuplicateUnsentTakesStillExistAfterUpgradeAndOnlyNewestEligible() {
        val wordDir = tmp.newFolder("words")
        val expressionDir = tmp.newFolder("expressions")
        val words = PronunciationStore.isolated(wordDir, core360Roster())
        words.addAttempt(2, "synthetic old draft", false, wav(), false)
        val wordSnapshot = words.snapshot().toString()
        val wordAttempt = words.snapshot().words()[1].attempts().single()
        val expr = PronunciationStore.isolatedExpressions(expressionDir)
        expr.mergeExpressions((1..50).map {
            ExpressionPrompt("E" + it.toString().padStart(6, '0'),
                if (it % 2 == 0) "phrase" else "sentence",
                "Synthetic prompt " + it.toString())
        })
        expr.addAttempt(9, "", false, wav(), false)
        val prompt = expr.snapshot().words().first { it.wordId() == 9 }
        val existing = prompt.latest()!!
        val firstId = existing.getString("attempt_id")
        val oldState = expr.snapshot()
        val newestId = UUID.randomUUID().toString()
        val duplicate = JSONObject(existing.toString()).put("attempt_id", newestId)
            .put("created_at", "2026-12-26T13:01:00Z")
        oldState.words().first { it.wordId() == 9 }.getJSONArray("attempts").put(duplicate)
        expr.audioFile(newestId).writeBytes(wav())
        File(expressionDir, "state.json").writeText(oldState.toString())

        // Simulate reopening the previous persisted schema without reading any real application data.
        val reopened = PronunciationStore.isolatedExpressions(expressionDir)
        val current = reopened.snapshot().words().first { it.wordId() == 9 }
        assertEquals(50, reopened.snapshot().words().size)
        assertEquals(2, current.attempts().size)
        assertEquals(firstId, current.attempts().first().getString("attempt_id"))
        assertTrue(current.attempts().first().withheld())
        assertEquals(newestId, current.latest()!!.getString("attempt_id"))
        assertEquals(1, current.attempts().count { it.isExpressionDraft() && !it.withheld() })
        assertArrayEquals(wav(), reopened.audioFile(firstId).readBytes())
        assertArrayEquals(wav(), reopened.audioFile(newestId).readBytes())
        assertEquals(reopened.snapshot().toString(), PronunciationStore.isolatedExpressions(expressionDir).snapshot().toString())

        // Choosing a different current take or deleting an old local take cannot modify the word pool.
        reopened.deleteExpressionDraft(firstId)
        assertArrayEquals(wav(), reopened.audioFile(newestId).readBytes())
        // Cross-day rerecord replaces the old audio/outbox but retains proof of actual practice.
        reopened.addAttempt(9, "", true, wav(), false)
        val finalPrompt = reopened.snapshot().words().first { it.wordId() == 9 }
        assertEquals(1, finalPrompt.attempts().size)
        assertNotEquals(newestId, finalPrompt.latest()!!.getString("attempt_id"))
        assertFalse(reopened.audioFile(newestId).exists())
        val practice = finalPrompt.getJSONArray("practice_history").getJSONObject(0)
        assertEquals(newestId, practice.getString("attempt_id"))
        assertEquals(duplicate.getString("created_at"), practice.getString("created_at"))
        assertEquals(duplicate.getString("audio_sha256"), practice.getString("audio_sha256"))
        assertFalse(practice.has("transcript"))
        assertFalse(practice.has("batch_id"))
        assertEquals(reopened.snapshot().toString(), PronunciationStore.isolatedExpressions(expressionDir).snapshot().toString())
        assertEquals(wordSnapshot, PronunciationStore.isolated(wordDir, core360Roster()).snapshot().toString())
        assertArrayEquals(wav(), words.readAudio(wordAttempt))
    }
}
