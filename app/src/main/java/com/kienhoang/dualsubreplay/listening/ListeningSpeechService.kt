package com.kienhoang.dualsubreplay.listening

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.kienhoang.dualsubreplay.MainActivity
import com.kienhoang.dualsubreplay.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.Locale

internal data class ListeningPlaybackState(
    val packId: String? = null,
    val currentLine: Int = 0,
    val playing: Boolean = false,
    val paused: Boolean = false,
    val error: String? = null,
    /** Android TTS reports these character positions only when its engine supports range callbacks. */
    val spokenStart: Int = 0,
    val spokenEnd: Int = 0,
    val hasWordTimings: Boolean = false,
    val voiceName: String? = null,
    /** True only after a one-sentence recall playback has completely finished. */
    val finished: Boolean = false,
)

internal fun ListeningPlaybackState.retryFailure(message: String): ListeningPlaybackState =
    copy(
        playing = false, paused = true, error = message, finished = false, voiceName = null,
        spokenStart = 0, spokenEnd = 0, hasWordTimings = false,
    )

/** Kept outside Compose so the foreground Service can update the current line. */
internal object ListeningPlayback {
    val state = MutableStateFlow(ListeningPlaybackState())

    fun start(
        context: Context,
        pack: ListeningPack,
        lineIndex: Int = 0,
        oneShot: Boolean = false,
    ) {
        val intent =
            Intent(context, ListeningSpeechService::class.java).apply {
                action = ListeningSpeechService.PLAY
                putExtra(ListeningSpeechService.CONTENT, pack.toJson().toString())
                putExtra(ListeningSpeechService.LINE, lineIndex)
                putExtra(ListeningSpeechService.ONE_SHOT, oneShot)
            }
        ContextCompat.startForegroundService(context, intent)
    }

    fun pause(context: Context) {
        context.startService(Intent(context, ListeningSpeechService::class.java).apply { action = ListeningSpeechService.PAUSE })
    }

    fun resume(context: Context) {
        context.startService(Intent(context, ListeningSpeechService::class.java).apply { action = ListeningSpeechService.RESUME })
    }

    fun tryLocal(context: Context) {
        context.startService(Intent(context, ListeningSpeechService::class.java).apply { action = ListeningSpeechService.TRY_LOCAL })
    }

    fun stop(context: Context) {
        context.startService(Intent(context, ListeningSpeechService::class.java).apply { action = ListeningSpeechService.STOP })
    }
}

/**
 * Background dialogue playback. Prefers the same Google web voice as Practice when connected,
 * keeps successful MP3 recordings for later offline listening. Android TTS is used only when
 * selected in settings or explicitly requested after an error. Never changes YouTube's playback.
 */
internal class ListeningSpeechService :
    Service(),
    TextToSpeech.OnInitListener {
    companion object {
        const val PLAY = "offline-listening.PLAY"
        const val PAUSE = "offline-listening.PAUSE"
        const val RESUME = "offline-listening.RESUME"
        const val TRY_LOCAL = "offline-listening.TRY_LOCAL"
        const val STOP = "offline-listening.STOP"
        const val CONTENT = "dialogue"
        const val LINE = "line"
        const val ONE_SHOT = "one_shot"
        private const val CHANNEL = "offline_listening"
        private const val NOTICE = 18209
    }

    private val handler = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ready = false
    private var pack: ListeningPack? = null
    private var index = 0
    private var running = false
    private var oneShot = false
    private var utteranceGeneration = 0L
    private var activeUtterance: String? = null
    private var voiceName: String? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var speechJob: Job? = null
    private var player: MediaPlayer? = null
    private var natural: ListeningNaturalVoice? = null
    private var generation = 0L
    // A fallback is an explicit choice for this playback session; pause/resume must not switch it.
    private var useLocalVoice = false
    private var pendingLocalGeneration: Long? = null
    private var playerPrepared = false
    private var destroyed = false

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL,
                "离线英语听力",
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        if (intent?.action == STOP) {
            stopNow()
            return START_NOT_STICKY
        }
        if (intent?.action == PAUSE) {
            pauseNow()
            return START_NOT_STICKY
        }
        if (intent?.action == TRY_LOCAL) {
            if (pack != null && !running) {
                useLocalVoice = true
                running = true
                speakLine()
            }
            return START_NOT_STICKY
        }
        if (intent?.action == RESUME) {
            if (pack != null && !running) {
                running = true
                val media = player
                if (media != null && playerPrepared) {
                    runCatching { media.start() }.onSuccess {
                        ListeningPlayback.state.value =
                            ListeningPlayback.state.value.copy(playing = true, paused = false, error = null)
                    }.onFailure { pauseForRetry("缓存音频无法恢复，请重试或选择本机语音。") }
                } else {
                    speakLine()
                }
            }
            return START_NOT_STICKY
        }
        if (intent?.action != PLAY) return START_NOT_STICKY
        try {
            val parsed = ListeningPack.fromJson(org.json.JSONObject(intent.getStringExtra(CONTENT) ?: ""))
            pack = parsed
            index = intent.getIntExtra(LINE, 0).coerceIn(0, parsed.lines.lastIndex)
            oneShot = intent.getBooleanExtra(ONE_SHOT, false)
            useLocalVoice = !getSharedPreferences("dual_sub_preferences", MODE_PRIVATE)
                .getBoolean("listening_natural_voice", true)
            running = true
            cancelCurrentAudio()
            ListeningPlayback.state.value = ListeningPlaybackState(parsed.id, index, true)
            startForeground(NOTICE, notification())
            speakLine()
        } catch (e: Exception) {
            reportError("对话无法播放：" + (e.message ?: "未知错误"))
        }
        return START_NOT_STICKY
    }

    override fun onInit(status: Int) {
        // A failing engine can call onInit before TextToSpeech's constructor returns.
        handler.post { if (!destroyed) finishLocalInitialization(status) }
    }

    private fun finishLocalInitialization(status: Int) {
        if (status != TextToSpeech.SUCCESS) {
            localInitializationFailed("系统 TTS 初始化失败，请检查语音引擎")
            return
        }
        val engine = tts ?: return
        // Honour the system's chosen offline English voice first. This lets users switch to
        // an installed neural TTS engine (Kokoro/Piper) without bundling its models in this APK.
        val currentVoice = engine.voice
        val voice =
            currentVoice?.takeIf {
                it.locale.language == Locale.ENGLISH.language && !it.isNetworkConnectionRequired
            } ?: engine.voices
                ?.filter { it.locale.language == Locale.ENGLISH.language && !it.isNetworkConnectionRequired }
                ?.sortedWith(
                    compareByDescending<android.speech.tts.Voice> { it.quality }
                        .thenByDescending { it.locale.country == "US" },
                )?.firstOrNull()
        if (voice == null || engine.setVoice(voice) < TextToSpeech.SUCCESS) {
            localInitializationFailed("未找到离线英语语音包，请在系统文字转语音设置中下载")
            return
        }
        voiceName = voice.name
        engine.setSpeechRate(0.90f)
        engine.setOnUtteranceProgressListener(
            object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit

                override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
                    handler.post {
                        if (running && utteranceId == activeUtterance) {
                            val previous = ListeningPlayback.state.value
                            if (previous.playing && previous.packId == pack?.id) {
                                ListeningPlayback.state.value =
                                    previous.copy(
                                        spokenStart = start.coerceAtLeast(0),
                                        spokenEnd = end.coerceAtLeast(start),
                                        hasWordTimings = true,
                                    )
                            }
                        }
                    }
                }

                override fun onDone(utteranceId: String?) {
                    handler.post {
                        if (running && utteranceId == activeUtterance) {
                            nextLine()
                        }
                    }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    handler.post {
                        if (running && utteranceId == activeUtterance) {
                            pauseForRetry("TTS 朗读失败，检查离线语音包")
                        }
                    }
                }
            },
        )
        ready = true
        if (running && useLocalVoice && pendingLocalGeneration == generation) speakLocal()
    }

    private fun localInitializationFailed(message: String) {
        val requested = running && useLocalVoice && pendingLocalGeneration == generation
        ready = false
        pendingLocalGeneration = null
        runCatching { tts?.shutdown() }
        tts = null
        // A stale local initialization must not stop another, now-playing Google request.
        if (requested) pauseForRetry(message)
    }

    private fun speakLine() {
        val current = pack ?: return
        if (!running) return
        val line = current.lines.getOrNull(index) ?: return stopNow()
        cancelCurrentAudio()
        val requestId = generation
        val preferOnline = !useLocalVoice
        ListeningPlayback.state.value = ListeningPlaybackState(
            current.id,
            index,
            true,
            voiceName = if (preferOnline) "正在准备 Google 合成发音" else "正在准备本机语音",
        )
        getSystemService(NotificationManager::class.java).notify(NOTICE, notification())
        if (!preferOnline) {
            speakLocal()
            return
        }
        speechJob = scope.launch {
            val file = (natural ?: ListeningNaturalVoice(this@ListeningSpeechService).also { natural = it })
                .cachedOrDownload(line.en)
            if (!running || generation != requestId) return@launch
            if (file != null) {
                playRecording(file, requestId)
            } else {
                // Explicit choice: a failed download has not completed this listening line.
                pauseForRetry("未缓存且 Google 发音暂不可用")
            }
        }
    }

    /** Starts preparing the cached Google MP3 without blocking the UI thread. */
    private fun playRecording(file: java.io.File, requestId: Long) {
        try {
            val media = MediaPlayer()
            player = media
            playerPrepared = false
            media.setDataSource(file.absolutePath)
            media.setOnCompletionListener { completed ->
                if (running && requestId == generation && player === completed) nextLine()
            }
            media.setOnErrorListener { failed, _, _ ->
                if (requestId == generation && player === failed) {
                    // Decoder errors follow the same explicit retry path as network errors.
                    // Never automatically replay as a different voice.
                    pauseForRetry("Google 缓存音频播放失败，请重试或选择本机语音。")
                }
                true
            }
            media.setOnPreparedListener { prepared ->
                if (running && requestId == generation && player === prepared) {
                    playerPrepared = true
                    runCatching { prepared.start() }.onSuccess {
                        ListeningPlayback.state.value = ListeningPlayback.state.value.copy(
                            voiceName = "Google 合成发音 · 已缓存可离线播放",
                        )
                    }.onFailure {
                        pauseForRetry("Google 缓存音频播放失败，请重试或选择本机语音。")
                    }
                }
            }
            media.prepareAsync()
        } catch (_: Exception) {
            if (requestId == generation) pauseForRetry("Google 缓存音频播放失败，请重试或选择本机语音。")
        }
    }

    /** Used only after the learner chose this playback source. */
    private fun speakLocal() {
        if (!running || !useLocalVoice) return
        pendingLocalGeneration = generation
        if (tts == null) {
            try {
                tts = TextToSpeech(this, this)
            } catch (_: Exception) {
                localInitializationFailed("系统 TTS 初始化失败，请检查语音引擎")
            }
            return
        }
        if (!ready) return
        pendingLocalGeneration = null
        val current = pack ?: return
        val line = current.lines.getOrNull(index) ?: return stopNow()
        val utteranceId = "${current.id}:${index}:${++utteranceGeneration}"
        activeUtterance = utteranceId
        ListeningPlayback.state.value = ListeningPlayback.state.value.copy(
            playing = true,
            paused = false,
            error = null,
            voiceName = voiceName?.let { "本机语音 · $it" } ?: "本机 TTS",
        )
        val result = runCatching { tts?.speak(line.en, TextToSpeech.QUEUE_FLUSH, null, utteranceId) }.getOrNull()
        if (result != TextToSpeech.SUCCESS) pauseForRetry("离线发音失败")
    }

    private fun nextLine() {
        if (oneShot) {
            running = false
            cancelCurrentAudio()
            ListeningPlayback.state.value =
                ListeningPlayback.state.value.copy(playing = false, paused = false, finished = true)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        index++
        if (index >= (pack?.lines?.size ?: 0)) {
            running = false
            cancelCurrentAudio()
            ListeningPlayback.state.value = ListeningPlayback.state.value.copy(
                playing = false, paused = false, finished = true,
            )
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        } else speakLine()
    }

    private fun releasePlayer() {
        val old = player
        player = null
        playerPrepared = false
        runCatching { old?.release() }
    }

    private fun cancelCurrentAudio() {
        generation++
        speechJob?.cancel()
        speechJob = null
        activeUtterance = null
        pendingLocalGeneration = null
        releasePlayer()
        runCatching { tts?.stop() }
    }

    private fun notification(): android.app.Notification {
        val open =
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val stop =
            PendingIntent.getService(
                this,
                1,
                Intent(this, ListeningSpeechService::class.java).apply { action = STOP },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        return NotificationCompat
            .Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_app_logo_mark)
            .setContentTitle(pack?.title ?: "离线英语听力")
            // A notification on a blind-recall screen must not reveal the sentence.
            .setContentText(if (oneShot) "正在练习第 ${index + 1} 句" else pack?.lines?.getOrNull(index)?.en ?: "正在朗读")
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(android.R.drawable.ic_media_pause, "停止", stop)
            .build()
    }

    /** Pause the current sentence, keep the pack and position for explicit resume. */
    private fun pauseNow() {
        if (!running) return
        running = false
        val media = player
        if (media != null && playerPrepared) {
            if (runCatching { media.pause() }.isFailure) {
                pauseForRetry("暂停音频失败，请重试或选择本机语音。")
                return
            }
        } else {
            // Preparing/downloading or TTS startup can complete later: cancel this generation.
            cancelCurrentAudio()
        }
        ListeningPlayback.state.value = ListeningPlayback.state.value.copy(playing = false, paused = true)
        getSystemService(NotificationManager::class.java).notify(NOTICE, notification())
    }

    private fun pauseForRetry(message: String) {
        // Keep the same pack/index and foreground service so the existing retry button works.
        // Invalidate pending callbacks before announcing the error to the UI.
        running = false
        cancelCurrentAudio()
        ListeningPlayback.state.value = ListeningPlayback.state.value.retryFailure(message)
        getSystemService(NotificationManager::class.java).notify(NOTICE, notification())
    }

    private fun reportError(message: String) {
        ListeningPlayback.state.value = ListeningPlaybackState(pack?.id, index, false, error = message)
        running = false
        cancelCurrentAudio()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun stopNow() {
        running = false
        cancelCurrentAudio()
        ListeningPlayback.state.value = ListeningPlaybackState(pack?.id, index, false)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        destroyed = true
        handler.removeCallbacksAndMessages(null)
        cancelCurrentAudio()
        scope.cancel()
        tts?.shutdown()
        tts = null
        ready = false
        super.onDestroy()
    }
}
