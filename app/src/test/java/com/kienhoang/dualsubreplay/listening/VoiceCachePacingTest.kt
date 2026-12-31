package com.kienhoang.dualsubreplay.listening

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VoiceCachePacingTest {
    @Test fun zeroGapRunsSeriallyWithoutAnExtraTimer() = runTest {
        val timer = VoiceCachePacer(0) { testScheduler.currentTime }
        val starts = mutableListOf<Long>()
        repeat(3) { launch { timer.next {
            starts.add(testScheduler.currentTime)
            kotlinx.coroutines.delay(100)
        } } }
        advanceUntilIdle()
        assertEquals(listOf(0L, 100L, 200L), starts)
        assertEquals("0 ms", voiceGapLabel(0))
    }

    @Test fun shorteningAndExtendingLiveDelayBothUseLastCompletion() = runTest {
        val timer = VoiceCachePacer(2_000) { testScheduler.currentTime }
        val requests = mutableListOf<Long>()
        val job = launch {
            repeat(3) { timer.next { requests.add(testScheduler.currentTime) } }
        }
        advanceTimeBy(300)
        timer.change(500)
        advanceTimeBy(300)
        assertEquals(listOf(0L, 500L), requests)
        timer.change(5_000)
        advanceTimeBy(4_899)
        assertEquals(2, requests.size)
        job.join()
        assertEquals(listOf(0L, 500L, 5500L), requests)
    }

    @Test fun concurrentPreloadersRespectGapAfterCompletionAndCanCancel() = runTest {
        val timer = VoiceCachePacer(500) { testScheduler.currentTime }
        val starts = mutableListOf<Long>()
        repeat(2) { launch { timer.next {
            starts.add(testScheduler.currentTime)
            kotlinx.coroutines.delay(400)
        } } }
        val cancelled = launch { timer.next { fail("cancelled request") } }
        advanceTimeBy(700)
        cancelled.cancel()
        advanceUntilIdle()
        assertEquals(listOf(0L, 900L), starts)
    }

    @Test fun distinguishesIntentionalWaitFromStallAndPrintsLocalTimes() {
        val run = VoiceRun(1000, 1000, backgroundAt = 2000, backgroundCount = 1,
            lastRequest = 3000, lastSuccess = 4000, lastSuccessTick = 4000, lastStepTick = 4000)
        val s = VoiceInventory(setOf("a"), setOf("b"), setOf("a"), running = true, run = run, phase = VoicePhase.WAIT)
        assertFalse(run.stalled(64000, s.phase, 60000))
        val text = s.noticeText(true, true, 60000, 64000, 64000)
        assertTrue(text.title.contains(voiceTime(64000)))
        assertTrue(text.line.contains("后台 +1"))
        assertTrue(text.detail.contains("最近请求 " + voiceTime(3000)))
        assertTrue(text.detail.contains("成功 " + voiceTime(4000)))
        assertTrue(s.copy(phase = VoicePhase.FETCH).noticeText(true, true, 500, 64000, 64000).line.contains("停滞"))
    }
}
