package com.kienhoang.dualsubreplay.listening

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect

/** Explicit user-initiated dataSync; independent of the English page and the playback service. */
internal class PronunciationVoiceCacheDownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var task: Job? = null
    private var observer: Job? = null
    private var finished = false
    private var stopMessage = "已暂停，保留已缓存语音"
    private val manager get() = getSystemService(NotificationManager::class.java)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == PAUSE) {
            task?.cancel()
            if (task == null) end(stopMessage, showResult = false)
            return START_NOT_STICKY
        }
        if (task?.isActive == true) return START_NOT_STICKY
        finished = false
        stopMessage = "已暂停，保留已缓存语音"
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Google 语音缓存", NotificationManager.IMPORTANCE_LOW)
                .apply { description = "单词与短句示范音的后台缓存进度和结果" },
        )
        // Promptly become foreground even while the local inventory is still being scanned.
        try {
            ServiceCompat.startForeground(this, NOTICE,
                notification(PronunciationVoiceCache.state.value, running = true),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } catch (_: Exception) {
            end("系统未允许后台缓存，请回到应用重试", showResult = false)
            return START_NOT_STICKY
        }
        if (!PronunciationVoiceCache.state.value.running) {
            end(stopMessage, showResult = false)
            return START_NOT_STICKY
        }
        observer = scope.launch {
            PronunciationVoiceCache.state.collect { s ->
                if (s.running && !finished) notify(s, running = true)
            }
        }
        task = scope.launch {
            var message = stopMessage
            try {
                message = PronunciationVoiceCache.download(applicationContext)
            } catch (_: CancellationException) {
                message = stopMessage
            } catch (_: Exception) {
                message = "后台缓存中断，已下载语音保留，可重试缺失项"
            } finally {
                end(message, showResult = true)
            }
        }
        return START_NOT_STICKY
    }

    private fun notification(s: VoiceInventory, running: Boolean): Notification {
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 36112, it,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val text = if (running && s.scanning) "正在检查本机缓存…"
            else if (running) "已缓存 ${s.done}/${s.all.size}" +
                if (s.failed > 0) " · 失败 ${s.failed}" else ""
            else "${s.done}/${s.all.size} · ${s.message}"
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(if (running) android.R.drawable.stat_sys_download else android.R.drawable.stat_sys_download_done)
            .setContentTitle(if (running) "Replay · Google 语音缓存" else "Replay · 语音缓存结果")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setOngoing(running)
            .setAutoCancel(!running)
            .apply {
                if (running) {
                    setProgress(s.all.size, s.done, s.scanning || s.all.isEmpty())
                    val pause = PendingIntent.getService(this@PronunciationVoiceCacheDownloadService, 36113,
                        Intent(this@PronunciationVoiceCacheDownloadService, PronunciationVoiceCacheDownloadService::class.java)
                            .setAction(PAUSE), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                    addAction(Notification.Action.Builder(null, "暂停", pause).build())
                }
            }
            .build()
    }

    @SuppressLint("MissingPermission")
    private fun notify(s: VoiceInventory, running: Boolean) {
        // On Android 13+ a denied notification permission hides the notification, but
        // the user-started foreground task is still allowed. Keep the page state usable.
        runCatching { manager.notify(NOTICE, notification(s, running)) }
    }

    private fun end(message: String, showResult: Boolean) {
        if (finished) return
        finished = true
        observer?.cancel()
        PronunciationVoiceCache.finishDownload(message)
        stopForeground(STOP_FOREGROUND_REMOVE)
        if (showResult) notify(PronunciationVoiceCache.state.value, running = false)
        stopSelf()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopMessage = "达到 Android 后台运行时限，已缓存语音保留"
        task?.cancel()
        // The system requires an immediate stop when the dataSync time budget expires.
        end(stopMessage, showResult = true)
    }

    override fun onDestroy() {
        if (!finished && PronunciationVoiceCache.state.value.running) {
            finished = true
            PronunciationVoiceCache.finishDownload("后台缓存已停止，已下载语音保留")
        }
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        internal const val CHANNEL = "replay_pronunciation_voice_cache"
        internal const val NOTICE = 36111
        private const val START = "replay.pronunciation.CACHE_START"
        private const val PAUSE = "replay.pronunciation.CACHE_PAUSE"

        fun start(context: Context) {
            if (!PronunciationVoiceCache.beginDownload()) return
            try {
                ContextCompat.startForegroundService(context,
                    Intent(context, PronunciationVoiceCacheDownloadService::class.java).setAction(START))
            } catch (_: Exception) {
                PronunciationVoiceCache.finishDownload("系统未允许后台缓存，请回到应用重试")
            }
        }

        fun pause(context: Context) {
            if (!PronunciationVoiceCache.state.value.running) return
            runCatching {
                context.startService(Intent(context, PronunciationVoiceCacheDownloadService::class.java).setAction(PAUSE))
            }
        }
    }
}
