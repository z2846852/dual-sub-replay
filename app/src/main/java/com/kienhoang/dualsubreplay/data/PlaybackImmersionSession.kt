package com.kienhoang.dualsubreplay.data

import java.time.LocalDate

/**
 * Owns the lifetime of one contiguous stretch of visible playback. Media positions from different
 * videos/languages, or from opposite sides of a pause or seek, cannot form a watched interval.
 * The database callback is batched. It receives no bytes or learner content, only credited totals.
 * Called on the playback UI thread.
 */
internal class PlaybackImmersionSession(
    private val elapsedMs: () -> Long,
    private val today: () -> LocalDate,
    private val record: (List<ImmersionDelta>) -> Unit,
) {
    private val tracker = ImmersionTimeTracker()
    private val accumulator = ImmersionAccumulator()
    private var activeVideo: String? = null
    private var activeLanguage: String? = null

    fun tick(videoId: String, language: String?, mediaMs: Long, playing: Boolean) {
        val now = elapsedMs()
        if (!playing || language == null) {
            forgetPosition()
        } else {
            if (videoId != activeVideo || language != activeLanguage) {
                tracker.reset()
                activeVideo = videoId
                activeLanguage = language
            }
            val credited = tracker.onTick(now, mediaMs, playing = true)
            if (credited > 0L) accumulator.add(today(), language, videoId, credited)
        }
        if (accumulator.shouldFlush(now)) flush(now)
    }

    /** Explicit boundaries must work even if the player sent no tick while paused/backgrounded. */
    fun interrupt() {
        forgetPosition()
        flush(elapsedMs())
    }

    private fun forgetPosition() {
        tracker.reset()
        activeVideo = null
        activeLanguage = null
    }

    private fun flush(now: Long) {
        val deltas = accumulator.drain(now)
        if (deltas.isNotEmpty()) record(deltas)
    }
}
