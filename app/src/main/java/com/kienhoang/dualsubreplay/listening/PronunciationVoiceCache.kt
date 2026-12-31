package com.kienhoang.dualsubreplay.listening

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import com.kienhoang.dualsubreplay.translation.GoogleSpeechHealth
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.kienhoang.dualsubreplay.BuildConfig
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.kienhoang.dualsubreplay.translation.MAX_GOOGLE_SPEECH_CHARS
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

internal enum class VoicePhase(val label: String) {
    IDLE(""), QUEUED("本机排队"), WAIT("本机间隔"), FETCH("请求示范音"),
}

internal data class VoiceInventory(
    val words: Set<String> = emptySet(), val phrases: Set<String> = emptySet(),
    val ready: Set<String> = emptySet(), val failed: Int = 0,
    val running: Boolean = false, val scanning: Boolean = false, val message: String = "",
    val run: VoiceRun = VoiceRun(),
    val phase: VoicePhase = VoicePhase.IDLE,
    val lastFetchMs: Long? = null, val perMinute: Long? = null,
) {
    val all = words + phrases
    val done = all.count { it in ready }
    val missing get() = all.size - done
    val fraction get() = if (all.isEmpty()) 0f else done.toFloat() / all.size
    fun queue(): List<String> {
        val left = words.filterNot(ready::contains)
        val right = phrases.filterNot { it in ready || it in words }
        return buildList {
            for (i in 0 until maxOf(left.size, right.size)) {
                left.getOrNull(i)?.let { add(it) }
                right.getOrNull(i)?.let { add(it) }
            }
        }
    }
}

/** The background service and on-demand playback share the same exact local MP3s. */
internal interface PracticeVoiceBackend {
    fun prompts(): Pair<Set<String>, Set<String>>
    fun cached(text: String): Boolean
    suspend fun download(text: String, onFailure: (String) -> Unit): Boolean
}

private class LocalPracticeVoiceBackend(private val app: Context, val onRequest: () -> Unit) : PracticeVoiceBackend {
    private val voice = ListeningNaturalVoice(app)
    override fun prompts(): Pair<Set<String>, Set<String>> {
        fun texts(store: PronunciationStore) = store.snapshot().words().map { it.wordText() }
            .filter { it.isNotBlank() }.toCollection(linkedSetOf())
        return texts(PronunciationStore.open(app)) to texts(PronunciationStore.openExpressions(app))
    }
    override fun cached(text: String) = voice.cached(text) != null
    override suspend fun download(text: String, onFailure: (String) -> Unit) =
        voice.cachedOrDownloadWithReason(text, onRequest, onFailure) != null
}

/** Opening the page only scans disk. Only an explicit user action starts the foreground
 * data-sync service. No recordings, results, notes or transcriptions are sent. */
internal object PronunciationVoiceCache {
    private val scanScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val progress = MutableStateFlow(VoiceInventory())
    val state = progress.asStateFlow()
    private var scanJob: Job? = null
    private var scanGeneration = 0L
    @Volatile private var testBackend: PracticeVoiceBackend? = null

    private fun backend(app: Context, onRequest: () -> Unit = {}) =
        testBackend ?: LocalPracticeVoiceBackend(app, onRequest)

    internal fun backgrounded() = progress.update { s ->
        s.copy(run = s.run.copy(backgroundAt = System.currentTimeMillis()))
    }

    internal fun missedUpdates(seconds: Long) = progress.update { s ->
        s.copy(run = s.run.copy(longestSilence = maxOf(seconds, s.run.longestSilence)))
    }

    private fun phase(value: VoicePhase) = progress.update { s ->
        val now = SystemClock.elapsedRealtime()
        s.copy(phase = value, run = s.run.copy(lastStepTick = now,
            lastRequest = if (value == VoicePhase.FETCH) System.currentTimeMillis() else s.run.lastRequest))
    }

    fun available(text: String) = progress.update { s ->
        if (text !in s.all || text in s.ready) return@update s
        val tick = SystemClock.elapsedRealtime()
        val history = if (!s.running) s.run else s.run.copy(
            lastSuccess = System.currentTimeMillis(), lastSuccessTick = tick, lastStepTick = tick,
            backgroundCount = s.run.backgroundCount + if (VoiceVisibility.background.value) 1 else 0,
        )
        s.copy(ready = s.ready + text, run = history,
            failed = if (s.missing == 1) 0 else s.failed,
            message = if (s.missing == 1) "" else s.message)
    }

    /** A scan can be superseded by the user's download tap; it must not undo its state. */
    @Synchronized private fun publishScan(generation: Long, transform: (VoiceInventory) -> VoiceInventory) {
        if (generation == scanGeneration && !progress.value.running) progress.update(transform)
    }

    @Synchronized fun refresh(context: Context) {
        if (progress.value.running || scanJob?.isActive == true) return
        val generation = ++scanGeneration
        val app = context.applicationContext
        progress.update { it.copy(scanning = true) }
        scanJob = scanScope.launch {
            try {
                val (words, phrases, ready) = inventory(backend(app))
                val interrupted = VoiceCachePacing.interrupted(app)
                publishScan(generation) { previous ->
                    previous.copy(words = words, phrases = phrases, ready = ready, scanning = false,
                        failed = if (ready.size == (words + phrases).size) 0 else previous.failed,
                        message = when {
                            ready.size == (words + phrases).size -> ""
                            interrupted -> "上次后台缓存意外中断，原因未知，点击继续缓存"
                            else -> previous.message
                        })
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                publishScan(generation) { it.copy(message = "读取本机语音失败，点刷新重试") }
            } finally {
                publishScan(generation) { it.copy(scanning = false) }
            }
        }
    }

    @Synchronized internal fun beginDownload(): Boolean {
        if (progress.value.running) return false
        ++scanGeneration
        scanJob?.cancel()
        val run = VoiceRun(System.currentTimeMillis(), SystemClock.elapsedRealtime())
        progress.update { it.copy(running = true, scanning = true, failed = 0, message = "",
            run = run, lastFetchMs = null, perMinute = null) }
        return true
    }

    internal fun finishDownload(message: String) {
        progress.update { it.copy(running = false, scanning = false, message = message, phase = VoicePhase.IDLE) }
    }

    private suspend fun inventory(backend: PracticeVoiceBackend): Triple<Set<String>, Set<String>, Set<String>> {
        val (words, phrases) = backend.prompts()
        val ready = (words + phrases).filterTo(hashSetOf()) {
            currentCoroutineContext().ensureActive()
            backend.cached(it)
        }
        return Triple(words, phrases, ready)
    }

    /** Single owner: the Service's structured coroutine. Cache misses remain throttled,
     * already-written files survive pause/timeout, and page changes never own this job. */
    internal suspend fun download(context: Context): String = withContext(Dispatchers.IO) {
        var startedAt: Long? = null
        val source = backend(context.applicationContext) {
            startedAt = SystemClock.elapsedRealtime()
            phase(VoicePhase.FETCH)
        }
        val (words, phrases, ready) = inventory(source)
        currentCoroutineContext().ensureActive()
        progress.update { VoiceInventory(words, phrases, ready, running = true, run = it.run) }
        var streak = 0
        val pacing = VoiceCachePacing.get(context)
        val recent = ArrayDeque<Long>()
        val health = GoogleSpeechHealth.Shared
        for (text in progress.value.queue()) {
            currentCoroutineContext().ensureActive()
            if (source.cached(text)) { available(text); continue }
            if (text.length > MAX_GOOGLE_SPEECH_CHARS) {
                progress.update { it.copy(failed = it.failed + 1, message = "有题目超出 Google 长度限制") }
                continue
            }
            if (health.isResting()) break
            var reason = ""
            startedAt = null
            phase(VoicePhase.QUEUED)
            val saved = pacing.next(onWait = {
                phase(VoicePhase.WAIT)
            }) {
                phase(VoicePhase.QUEUED)
                if (source === testBackend) phase(VoicePhase.FETCH)
                source.download(text) { reason = it }
            }
            currentCoroutineContext().ensureActive()
            val end = SystemClock.elapsedRealtime()
            startedAt?.let { start ->
                if (saved) {
                    recent.addLast(end)
                    if (recent.size > 11) recent.removeFirst()
                }
                val elapsed = if (recent.size > 1) recent.last() - recent.first() else 0L
                progress.update { it.copy(lastFetchMs = end - start,
                    perMinute = if (elapsed > 0) 60_000L * (recent.size - 1) / elapsed else null) }
            }
            if (saved) {
                available(text)
                streak = 0
            } else {
                streak++
                progress.update { it.copy(failed = it.failed + 1,
                    message = reason.ifBlank { "Google 语音暂不可用" }) }
                if (streak >= 2 || health.isResting() || reason.contains("可用空间不足")) break
            }
        }
        // Recheck real files; on-demand playback can complete a request meanwhile.
        val actual = (words + phrases).filterTo(hashSetOf()) {
            currentCoroutineContext().ensureActive(); source.cached(it)
        }
        progress.update { it.copy(ready = actual) }
        val s = progress.value
        when {
            s.all.isEmpty() -> "暂无题目"
            s.missing == 0 -> "全部语音已缓存"
            health.isResting() -> {
                val pause = health.activePause()
                pause?.let { it.explanation() + "至 " + voiceTime(it.untilMs) } ?: s.message
            }
            else -> "还有 ${s.missing} 条未缓存，已保存的语音不受影响" +
                s.message.takeIf { it.isNotBlank() }?.let { "；$it" }.orEmpty()
        }
    }

    /** Same-process synthetic instrumentation only; never enabled in a release APK. */
    @Synchronized internal fun installTestBackend(backend: PracticeVoiceBackend?) {
        check(BuildConfig.DEBUG)
        check(!progress.value.running)
        ++scanGeneration
        scanJob?.cancel()
        testBackend = backend
        progress.value = VoiceInventory()
    }
}

@Composable
internal fun PracticeVoiceCacheBar(compact: Boolean = false, refreshKey: Int = 0) {
    val context = LocalContext.current
    fun notificationsAllowed() = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    var notificationAllowed by remember(context) { mutableStateOf(notificationsAllowed()) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        notificationAllowed = granted
        PronunciationVoiceCacheDownloadService.start(context)
    }
    val s by PronunciationVoiceCache.state.collectAsState()
    LaunchedEffect(context, refreshKey) { PronunciationVoiceCache.refresh(context) }
    val pacing = remember(context) { VoiceCachePacing.get(context) }
    val gap by pacing.interval.collectAsState()
    val pause by GoogleSpeechHealth.Shared.cooldown.collectAsState()
    var tick by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    var remaining by remember(pause) { mutableLongStateOf(pause?.remainingSeconds(System.currentTimeMillis()) ?: 0L) }
    LaunchedEffect(pause, s.running) {
        while (s.running || remaining > 0) {
            tick = SystemClock.elapsedRealtime()
            remaining = pause?.remainingSeconds(System.currentTimeMillis()) ?: 0L
            delay(1000)
        }
    }
    val total = s.all.size
    val title = when {
        s.scanning -> "Google 语音 · 检查本机…"
        total == 0 -> "Google 语音 · 暂无题目"
        else -> "Google 语音  ${s.done}/$total  ·  ${s.done * 100 / total}%"
    }
    Column(Modifier.fillMaxWidth().testTag("pronunciation_voice_cache")) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.labelLarge)
                if (!s.scanning && total > 0) {
                    val words = s.words.count(s.ready::contains)
                    val phrases = s.phrases.count(s.ready::contains)
                    Text("单词 $words/${s.words.size} · 短句 $phrases/${s.phrases.size}" +
                        if (s.failed > 0) " · 失败 ${s.failed}" else "", style = MaterialTheme.typography.labelSmall)
                }
            }
            TextButton(onClick = {
                if (s.running) PronunciationVoiceCacheDownloadService.pause(context)
                else if (!notificationsAllowed() && Build.VERSION.SDK_INT >= 33) {
                    permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    notificationAllowed = true
                    PronunciationVoiceCacheDownloadService.start(context)
                }
            }, enabled = s.running || remaining == 0L || (total > 0 && s.missing == 0),
                modifier = Modifier.testTag("pronunciation_cache_refresh")) {
                Text(when {
                    s.running -> "暂停"
                    remaining > 0L && s.missing > 0 -> "${remaining} 秒"
                    s.failed > 0 -> "重试缺失"
                    s.message.startsWith("已暂停") || s.message.contains("意外中断") -> "继续缓存"
                    total > 0 && s.missing == 0 -> "刷新"
                    else -> "后台缓存"
                })
            }
        }
        if (s.scanning) LinearProgressIndicator(Modifier.fillMaxWidth())
        else LinearProgressIndicator(progress = { s.fraction }, modifier = Modifier.fillMaxWidth())
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            VoiceGapControl(gap) { VoiceCachePacing.save(context, it) }
            val summary = listOfNotNull(
                s.phase.label.takeIf { s.running && it.isNotEmpty() },
                s.lastFetchMs?.let { "上次处理 ${it}ms" },
                s.perMinute?.let { "约 $it 条/分" },
            ).joinToString(" · ")
            if (summary.isNotBlank()) Text(summary, Modifier.weight(1f), style = MaterialTheme.typography.labelSmall)
        }
        val warning = when {
            remaining > 0 && s.missing > 0 -> pause?.explanation()
            s.running && s.run.stalled(tick, s.phase, gap) ->
                "进度停滞 · ${s.run.idleSeconds(tick)} 秒未新增，展开通知查看状态"
            else -> null
        }
        if (warning != null) Text(warning, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
        else if (s.message.isNotBlank()) Text(s.message, style = MaterialTheme.typography.labelSmall)
        if (s.run.backgroundAt > 0 || s.run.longestSilence > 0) {
            Text("后台累计 +${s.run.backgroundCount} · 最近成功 ${voiceTime(s.run.lastSuccess)}" +
                if (s.run.longestSilence > 0) " · 更新曾中断 ${s.run.longestSilence} 秒" else "",
                style = MaterialTheme.typography.labelSmall)
        }
        if (s.running && !notificationAllowed) Text("通知权限未开启，无法在通知栏查看进度", style = MaterialTheme.typography.labelSmall)
        else if (!compact && !s.running && s.missing > 0 && s.message.isBlank() && warning == null)
            Text("仅向 Google 发送缺少示范音的题目文字", style = MaterialTheme.typography.labelSmall)
    }
}
