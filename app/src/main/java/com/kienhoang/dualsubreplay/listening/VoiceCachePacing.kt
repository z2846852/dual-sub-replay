package com.kienhoang.dualsubreplay.listening

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

internal const val DEFAULT_VOICE_GAP_MS = 500L
internal val voiceGapRange = 0L..60_000L

internal class VoiceCachePacer(
    initialMs: Long,
    private val now: () -> Long = SystemClock::elapsedRealtime,
) {
    private val gap = MutableStateFlow(initialMs.coerceIn(voiceGapRange))
    val interval = gap.asStateFlow()
    private val batchLock = Mutex()
    private var finishedAt: Long? = null

    fun change(ms: Long) {
        require(ms in voiceGapRange)
        gap.value = ms
    }

    // Only preloaders share this lock. Never hold the playback lock during a pacing delay.
    suspend fun <T> next(onWait: () -> Unit = {}, request: suspend () -> T): T = batchLock.withLock {
        finishedAt?.let { last ->
            while (true) {
                val configured = gap.value
                val remaining = configured - (now() - last)
                if (remaining <= 0) break
                onWait()
                // Either direction takes effect immediately, measured from the same completion.
                withTimeoutOrNull(remaining) { gap.first { it != configured } }
            }
        }
        try {
            request()
        } finally {
            finishedAt = now()
        }
    }
}

internal object VoiceCachePacing {
    private const val KEY = "interval_ms"
    private fun preferences(context: Context) =
        context.applicationContext.getSharedPreferences("google_voice_cache", Context.MODE_PRIVATE)

    fun inFlight(context: Context, running: Boolean) {
        preferences(context).edit().putBoolean("active", running).apply()
    }

    fun interrupted(context: Context) = preferences(context).getBoolean("active", false)

    private var shared: VoiceCachePacer? = null

    @Synchronized fun get(context: Context): VoiceCachePacer =
        shared ?: VoiceCachePacer(preferences(context).getLong(KEY, DEFAULT_VOICE_GAP_MS)).also { shared = it }

    @Synchronized fun save(context: Context, ms: Long) {
        get(context).change(ms)
        preferences(context).edit().putLong(KEY, ms).apply()
    }
}

internal fun voiceGapLabel(ms: Long): String =
    if (ms == 0L) "0 ms" else if (ms % 1000L == 0L) "${ms / 1000} 秒" else "$ms ms"
