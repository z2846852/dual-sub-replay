package com.kienhoang.dualsubreplay.listening

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class OfflineAudioBatch(val goal: String, val texts: List<String>, val groups: List<String>)
internal data class OfflineAudioState(
    val goal: String = "", val total: Int = 0, val ready: Int = 0, val bytes: Long = 0,
    val running: Boolean = false, val pagesReady: Int = 0, val status: String = "", val failure: String = "",
)

internal class OfflineAudioDownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    private var userStop = "已暂停，已下载的文件保留。"
    private val manager get() = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == PAUSE) {
            job?.cancel()
            return START_NOT_STICKY
        }
        val batch = pending
        pending = null
        if (job?.isActive == true) return START_NOT_STICKY
        if (batch == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Replay 离线语音下载", NotificationManager.IMPORTANCE_LOW),
        )
        userStop = "已暂停，已下载的文件保留。"
        try {
            startForeground(ID, notification(_state.value))
        } catch (_: Exception) {
            _state.value = _state.value.copy(running = false, status = "系统不允许开始后台下载，请从应用内重试。")
            stopSelf(startId)
            return START_NOT_STICKY
        }
        job = scope.launch { download(batch, startId) }
        return START_NOT_STICKY
    }

    private fun notification(s: OfflineAudioState): Notification {
        val pause = PendingIntent.getService(this, 1, Intent(this, OfflineAudioDownloadService::class.java).setAction(PAUSE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 2, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        @Suppress("DEPRECATION")
        val n = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else Notification.Builder(this)
        return n.setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Replay 正在下载离线资源").setContentText(s.status)
            .setOnlyAlertOnce(true).setOngoing(true).setProgress(s.total, s.ready, s.total == 0)
            .setContentIntent(open).addAction(Notification.Action.Builder(null, "暂停", pause).build())
            .build()
    }

    @android.annotation.SuppressLint("MissingPermission") // Foreground service is valid even when notifications are hidden.
    private fun update(s: OfflineAudioState) {
        _state.value = s
        if (s.running) runCatching { manager.notify(ID, notification(s)) }
    }

    private suspend fun download(batch: OfflineAudioBatch, startId: Int) {
        val voice = ListeningNaturalVoice(applicationContext)
        val pages = OriginalLessonCache(applicationContext)
        var s = _state.value
        var consecutive = 0
        var pageFailures = 0
        try {
            val cached = withContext(Dispatchers.IO) { batch.texts.mapNotNull(voice::cached) }
            s = s.copy(ready = cached.size, bytes = cached.sumOf { it.length() }, status = "语音 ${cached.size} / ${s.total}")
            update(s)
            for ((i, text) in batch.texts.withIndex()) {
                currentCoroutineContext().ensureActive()
                if (withContext(Dispatchers.IO) { voice.cached(text) } != null) continue
                var why = ""
                val file = voice.cachedOrDownloadWithReason(text) { why = it }
                if (file != null) {
                    consecutive = 0
                    s = s.copy(ready = s.ready + 1, bytes = s.bytes + file.length(),
                        status = "语音 ${s.ready + 1} / ${s.total}")
                    update(s)
                } else {
                    consecutive++
                    if (s.failure.isEmpty() || !why.contains("暂时冷却")) {
                        s = s.copy(failure = "第 ${i + 1} 段：${why.ifBlank { "未知下载错误" }}")
                        update(s)
                    }
                    if (consecutive >= 3 || why.contains("HTTP 429") || why.contains("本机可用空间不足")) {
                        consecutive = 3
                        break
                    }
                }
                delay(350)
            }
            if (consecutive < 3) for ((i, group) in batch.groups.withIndex()) {
                currentCoroutineContext().ensureActive()
                s = s.copy(status = "正在保存原版课件 ${i + 1} / ${batch.groups.size}")
                update(s)
                val ok = withContext(Dispatchers.IO) { runInterruptible { pages.downloadGroup(group) } }
                if (ok) s = s.copy(pagesReady = s.pagesReady + 1)
                else pageFailures++
            }
            val files = withContext(Dispatchers.IO) { batch.texts.mapNotNull(voice::cached) }
            val complete = files.size == s.total && pageFailures == 0 && s.pagesReady == batch.groups.size
            s = s.copy(ready = files.size, bytes = files.sumOf { it.length() },
                status = if (complete) "整包下载完成。" else "还有资源未下载；已下载文件保留。")
        } catch (_: CancellationException) {
            s = s.copy(status = userStop)
        } catch (_: Exception) {
            s = s.copy(status = "后台下载中断，已下载文件保留。")
        } finally {
            _state.value = s.copy(running = false)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }
    override fun onTimeout(startId: Int, fgsType: Int) {
        userStop = "达到 Android 后台下载时限，已下载文件保留。"
        job?.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }
    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "replay_offline_audio"
        private const val ID = 36101
        private const val PAUSE = "replay.offline.audio.PAUSE"
        private val _state = MutableStateFlow(OfflineAudioState())
        val state = _state.asStateFlow()
        private var pending: OfflineAudioBatch? = null
        fun start(context: Context, batch: OfflineAudioBatch): String? {
            if (_state.value.running || pending != null) return "已有一个词包正在下载。"
            pending = batch
            _state.value = OfflineAudioState(goal = batch.goal, total = batch.texts.size, running = true,
                status = "正在检查已下载文件…")
            return try {
                ContextCompat.startForegroundService(context, Intent(context, OfflineAudioDownloadService::class.java))
                null
            } catch (_: Exception) {
                pending = null
                val message = "系统不允许开始后台下载，请留在应用内重试。"
                _state.value = _state.value.copy(running = false, status = message)
                message
            }
        }
        fun pause(context: Context) {
            if (_state.value.running) runCatching {
                context.startService(Intent(context, OfflineAudioDownloadService::class.java).setAction(PAUSE))
            }
        }
    }
}
