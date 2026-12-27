package com.kienhoang.dualsubreplay.listening

import kotlin.random.Random
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PronunciationQueueTest {
    private fun word(id: Int, vararg attempts: JSONObject, membership: String = "") =
        JSONObject().put("word_id", id).put("word", "answer $id").put("attempts", JSONArray(attempts.toList()))
            .also { if (membership.isNotEmpty()) it.put(membership, true) }
    private fun take(batch: String = "", grade: String = "", score: Int? = null, retest: Boolean = false) =
        JSONObject().put("batch_id", batch).put("retest", retest).also {
            if (grade != "") it.put("result", JSONObject().put("status", grade).also { r -> score?.let { n -> r.put("score", n) } })
        }
    private fun source(vararg entries: JSONObject) = JSONObject().put("words", JSONArray(entries.toList()))
        .put("batches", JSONArray().put(JSONObject().put("batch_id", "sent").put("uploaded", true))
            .put(JSONObject().put("batch_id", "frozen").put("uploaded", false)))
    private fun visible(rows: List<PronunciationOverviewRow>, options: PronunciationQueueOptions = PronunciationQueueOptions(),
                        query: String = "", sort: PronunciationOverviewSort = PronunciationOverviewSort.NUMBER) =
        filterAndSortOverview(rows, query, options, sort).map { it.key.label }
    private val all = PronunciationQueueOptions(excludeCompleted = false, excludeDeferred = false)
    private fun queue(vararg kinds: PronunciationWorkQueue) = PronunciationQueueOptions(queues = kinds.toSet())

    @Test fun independentExclusionsCoverAllFourCombinationsWithoutModifyingMembership() {
        val root = source(word(1, take("sent", "green", 96)), word(2, membership = "completed"),
            word(3, membership = "deferred"), word(4))
        val before = root.toString()
        val rows = root.pronunciationOverviewRows(false)
        assertEquals(listOf("1", "4"), visible(rows))
        assertEquals(listOf("1", "3", "4"), visible(rows, PronunciationQueueOptions(excludeDeferred = false)))
        assertEquals(listOf("1", "2", "4"), visible(rows, PronunciationQueueOptions(excludeCompleted = false)))
        assertEquals(listOf("1", "2", "3", "4"), visible(rows, all))
        assertEquals(before, root.toString())
    }

    @Test fun multiSelectMeansUnionAndTerminalExclusionsStayIndependentOfSearchAndQueue() {
        val rows = source(word(1), word(2, take("sent", "red", 57)), word(3, take("sent", "yellow")),
            word(4, take("sent", "green", 100)), word(5, take("frozen")), word(6, take("sent")),
            word(7, take("sent", "red", 45), membership = "deferred")).pronunciationOverviewRows(false)
        assertEquals(listOf("1","2","3"), visible(rows, queue(PronunciationWorkQueue.NEW, PronunciationWorkQueue.RETRY)))
        assertEquals(listOf("2","3","4"), visible(rows, queue(PronunciationWorkQueue.SCORED, PronunciationWorkQueue.RETRY)))
        assertEquals(listOf("5"), visible(rows, queue(PronunciationWorkQueue.UPLOAD)))
        assertEquals(listOf("3","6"), visible(rows, queue(PronunciationWorkQueue.CHECK_SCORE)))
        assertTrue(visible(rows, queue(PronunciationWorkQueue.RETRY), query = "7").isEmpty())
        assertEquals(listOf("2","4","1","3","5","6"), visible(rows, sort = PronunciationOverviewSort.LOW_SCORE))
        assertEquals(listOf("2","3","5","6","1","4","7"), visible(rows, all, sort = PronunciationOverviewSort.ATTENTION))
    }

    @Test fun newerEligibleAttemptIncludingRetestNeverBorrowsPriorScoreOrLosesPoolMembership() {
        val root = source(
            word(1, take("sent","green",99), take("sent","red",49,retest = true), membership = "completed"),
            word(2, take("sent","green",98), take("sent",retest = true), membership = "completed"),
            word(3, take("sent","red",45), take("frozen")),
            word(4, take("sent","red",35), take().put("withheld",true)),
            word(5, take().put("withheld",true)),
            word(6, take("sent","uncertain").also { it.getJSONObject("result").put("withdrawn", true).put("score",99) }),
        )
        val rows = root.pronunciationOverviewRows(false)
        val completed = rows[0]; val waiting = rows[1]; val upload = rows[2]
        val previous = rows[3]; val local = rows[4]; val withdrawn = rows[5]
        assertEquals("已完成", completed.membership)
        assertTrue(completed.retest && completed.matchesQueue(PronunciationWorkQueue.RETRY))
        assertEquals(49, completed.score)
        assertEquals("pending", waiting.stage)
        assertTrue(waiting.needsScoreCheck)
        assertNull(waiting.score)
        assertEquals("recorded", upload.stage)
        assertNull(upload.score)
        assertFalse(upload.needsScoreCheck)
        assertFalse(upload.matchesQueue(PronunciationWorkQueue.RETRY))
        assertEquals("red", previous.stage)
        assertEquals(35, previous.score)
        assertEquals("local", local.stage)
        assertFalse(local.unrecorded)
        assertFalse(local.needsScoreCheck)
        assertEquals("review", withdrawn.stage)
        assertNull(withdrawn.score)
        assertTrue(withdrawn.needsScoreCheck)
        assertFalse(withdrawn.matchesQueue(PronunciationWorkQueue.RETRY))
    }

    @Test fun untrustedLegacyGradeAndIncompleteExpressionRemainPullableWithoutInventingNumericScores() {
        val old = take("sent","red",40).also { it.getJSONObject("result").put("provisional",true) }
        val expression = source(word(1,old), word(2,take("sent","green",95))).pronunciationOverviewRows(true)
        assertEquals("review", expression[0].stage)
        assertFalse(expression[0].matchesQueue(PronunciationWorkQueue.RETRY))
        assertFalse(expression[0].matchesQueue(PronunciationWorkQueue.SCORED))
        assertNull(expression[0].score)
        assertEquals(listOf("E1","E2"), visible(expression, queue(PronunciationWorkQueue.CHECK_SCORE)))
        assertEquals(listOf("E2"), visible(expression, queue(PronunciationWorkQueue.SCORED)))
    }

    @Test fun archivedRetestAndUnsentAudioExplainHiddenWorkWithoutSilentlyClearingExclusions() {
        val rows = source(
            word(1, take("sent","green",95), take("sent","red",55,retest=true), membership="completed"),
            word(2, take("sent","green",95), take("sent",retest=true), membership="completed"),
            word(3, take("frozen"), membership="deferred"),
            word(4, take("sent","red",42), membership="deferred"), // previous score, explicitly set aside
            word(5, take("sent","green",96), membership="completed"), word(6),
        ).pronunciationOverviewRows(false)
        fun hidden(options: PronunciationQueueOptions) = hiddenPronunciationWork(rows, options).map { it.key.label }
        assertEquals(listOf("6"), visible(rows))
        assertEquals(listOf("1","2","3"), hidden(PronunciationQueueOptions()))
        assertEquals(listOf("1"), hidden(queue(PronunciationWorkQueue.RETRY)))
        assertEquals(listOf("2"), hidden(queue(PronunciationWorkQueue.CHECK_SCORE)))
        assertEquals(listOf("3"), hidden(PronunciationQueueOptions(excludeCompleted=false)))
        assertTrue(hidden(all).isEmpty())
    }

    @Test fun mixedNamespaceSearchAndNavigationNeverLeaveFilteredDisplayedOrder() {
        val rows = source(word(1),word(3,take("sent")),word(5,take("sent","yellow",70))).pronunciationOverviewRows(false) +
            source(word(1),word(2,take("frozen"))).pronunciationOverviewRows(true)
        assertEquals(listOf("E1"), visible(rows, query = "#e000001"))
        assertEquals(listOf("1"), visible(rows, query = "#01"))
        assertEquals(listOf("1","3","5","E1","E2"), visible(rows, query = "AnsWer"))
        val ids = rows.map { it.key }
        val subset = listOf(rows[2], rows[3], rows[1])
        assertEquals(ids[3], nextPronunciationPrompt(subset, ids[2], PronunciationJump.NEXT))
        assertEquals(ids[1], nextPronunciationPrompt(subset, ids[2], PronunciationJump.PREVIOUS))
        assertEquals(ids[3], nextOverviewPractice(subset, ids[2]))
        assertEquals(ids[2], nextOverviewPractice(subset, ids[3]))
        assertEquals(ids[3], nextOverviewUnrecorded(subset, ids[1]))
        assertNull(nextOverviewUnrecorded(subset, ids[3]))
        assertEquals(ids[2], nextPronunciationPrompt(subset, ids[4], PronunciationJump.NEXT))
        assertEquals(ids[1], nextPronunciationPrompt(subset, null, PronunciationJump.PREVIOUS))
        repeat(30) { assertTrue(nextPronunciationPrompt(subset, ids[2], PronunciationJump.RANDOM, Random(it)) in setOf(ids[1],ids[3])) }
        PronunciationJump.entries.forEach { jump -> assertNull(nextPronunciationPrompt(listOf(rows.first()),ids.first(),jump)) }
    }
}
