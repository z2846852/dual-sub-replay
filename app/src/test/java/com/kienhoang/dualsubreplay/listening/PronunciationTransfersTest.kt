package com.kienhoang.dualsubreplay.listening

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PronunciationTransfersTest {
    private fun row(id: Int, expression: Boolean) =
        PronunciationOverviewRow(PronunciationPromptKey(expression, id), "fixture", "new", null)

    @Test fun mixedRoundStartsWithBothKindsAndRemainsStableAtEveryGridWidth() {
        for ((n, m) in listOf(362 to 50, 1 to 0, 0 to 7, 2 to 12, 1 to 1, 0 to 0)) {
            val words = (1..n).map { row(it, false) }
            val expressions = (1..m).map { row(it, true) }
            val mixed = filterAndSortOverview((words + expressions).reversed(), "", PronunciationQueueOptions(),
                PronunciationOverviewSort.MIXED)
            if (n > 0 && m > 0) assertNotEquals(mixed[0].key.expression, mixed[1].key.expression)
            assertEquals(words, mixed.filterNot { it.key.expression })
            assertEquals(expressions, mixed.filter { it.key.expression })
            for (width in 1..6) {
                val lines = overviewLines(mixed, PronunciationOverviewLayout.GRID, width)
                assertEquals(mixed, lines.flatMap { it.rows })
                assertEquals(lines.size, lines.map { it.id }.distinct().size)
            }
        }
    }

    private fun take(id: String, expression: Boolean = false, batch: String = "", number: Int = 1) =
        ReviewTake(PronunciationPromptKey(expression, number), "fixture", id, batch, "", false, "", false)

    @Test fun latestSelectionPreservesRetestsAndFrozenBatchesWithoutCrossingStores() {
        val rows = listOf(take("a"), take("a", true), take("b", batch = "X", number = 2),
            take("c", batch = "X"), take("d"), take("e").copy(retest = true), take("f", true, "X"))
        val excluded = rows.excludeOlderGroups()
        val selected = rows.filterNot { it.group in excluded }
        assertEquals(setOf("a","b","c","e"), selected.consentedIds(false))
        assertEquals(setOf("a"), selected.consentedIds(true))
        assertNotEquals(rows[0].token, rows[1].token)
        assertEquals(rows[2].group, rows[3].group)
        assertNotEquals(rows[2].group, rows.last().group)
    }

    @Test fun inventoryCountsActualTakesAndKeepsWithheldAndUploadedAudioOutOfReview() {
        val attempts = JSONArray()
        for (id in listOf("local", "sent", "locked", "new", "older")) {
            attempts.put(JSONObject().put("attempt_id", id).put("withheld", id == "local")
                .put("batch_id", if (id in setOf("sent", "locked")) id else ""))
        }
        val bank = JSONObject().put("words", JSONArray().put(JSONObject().put("word_id", 1)
            .put("word", "fixture").put("attempts", attempts)))
            .put("batches", JSONArray().put(JSONObject().put("batch_id", "sent").put("uploaded", true)))
        val before = bank.toString()
        val inventory = bank.transferInventory(false)
        assertEquals(listOf("locked", "new", "older"), inventory.takes.map { it.id })
        assertEquals(1, inventory.awaiting)
        assertTrue(inventory.hasUploads)
        assertEquals(before, bank.toString())
    }
}
