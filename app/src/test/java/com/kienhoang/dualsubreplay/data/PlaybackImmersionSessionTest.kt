package com.kienhoang.dualsubreplay.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class PlaybackImmersionSessionTest {
    private val day = LocalDate.of(2026, 12, 27)
    private var clock = 0L
    private val batches = mutableListOf<List<ImmersionDelta>>()
    private val session = PlaybackImmersionSession({ clock }, { day }) { batches.add(it) }

    private fun tick(wall: Long, media: Long, video: String = "one", language: String? = "en", playing: Boolean = true) {
        clock = wall
        session.tick(video, language, media, playing)
    }

    @Test fun pauseWithoutAnyPausedTickNeverCreditsThePause() {
        tick(0, 1000)
        tick(40, 1040)
        clock = 50
        session.interrupt()
        tick(740, 1080)
        tick(780, 1120)
        session.interrupt()
        assertEquals(listOf(40L, 40L), batches.flatten().map { it.ms })
        assertEquals(listOf(1, 0), batches.flatten().map { it.videos })
    }

    @Test fun similarPositionsOnNewVideoOrNewLanguageCannotBridgeIntervals() {
        tick(0, 100)
        tick(40, 140)
        tick(400, 150, video = "two")
        tick(440, 190, video = "two")
        tick(800, 210, video = "two", language = "fr")
        tick(840, 250, video = "two", language = "fr")
        session.interrupt()
        assertEquals(listOf(ImmersionDelta(day, "en", 80, 2), ImmersionDelta(day, "fr", 40, 1)), batches.single())
    }

    @Test fun hiddenSeekingOrUnresolvedIntervalsAreExcludedEvenWithFrequentTicks() {
        tick(0, 0)
        tick(30, 30)
        tick(60, 60, playing = false)
        tick(200, 100)
        tick(230, 130)
        tick(260, 160, language = null)
        tick(400, 200)
        tick(430, 230)
        session.interrupt()
        session.interrupt()
        assertEquals(listOf(listOf(ImmersionDelta(day, "en", 90, 1))), batches)
    }

    @Test fun ordinaryPlayerTicksStillBatchAndFlushExactlyOnce() {
        tick(0, 0)
        for (i in 1L..29L) tick(i * 1000, i * 1000)
        assertTrue(batches.isEmpty())
        tick(30_000, 30_000)
        tick(30_050, 30_050)
        session.interrupt()
        session.interrupt()
        assertEquals(listOf(30_000L, 50L), batches.flatten().map { it.ms })
    }
}
