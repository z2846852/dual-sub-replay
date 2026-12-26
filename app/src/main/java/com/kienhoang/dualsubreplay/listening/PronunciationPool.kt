package com.kienhoang.dualsubreplay.listening

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaPlayer
import android.media.MediaRecorder
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/** Real 16 kHz mono PCM, not speech-to-text. Word mode retains its original cap. */
@Suppress("MissingPermission")
internal suspend fun recordPronunciation(
    stop: AtomicBoolean,
    maxSeconds: Int = WORD_RECORD_SECONDS,
    onLevel: (Float) -> Unit,
): ByteArray = withContext(Dispatchers.IO) {
    require(maxSeconds in WORD_RECORD_SECONDS..EXPRESSION_RECORD_SECONDS)
    val minimum = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
    require(minimum > 0) { "设备不支持录音格式" }
    val recorder = AudioRecord(MediaRecorder.AudioSource.MIC, SAMPLE_RATE,
        AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum, 4096))
    val pcm = ByteArrayOutputStream()
    val samples = ShortArray(512)
    var total = 0
    val voice = PronunciationVoiceGate()
    try {
        check(recorder.state == AudioRecord.STATE_INITIALIZED) { "无法初始化麦克风" }
        recorder.startRecording()
        check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "麦克风未开始录音" }
        while (!stop.get() && total < SAMPLE_RATE * maxSeconds) {
            currentCoroutineContext().ensureActive()
            val count = recorder.read(samples, 0, minOf(samples.size, SAMPLE_RATE * maxSeconds - total))
            check(count > 0) { "录音读取失败 " + count }
            val bytes = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN)
            var square = 0.0
            for (i in 0 until count) {
                val sample = samples[i]
                bytes.putShort(sample)
                val normalized = sample.toDouble() / 32768.0
                square += normalized * normalized
            }
            pcm.write(bytes.array())
            total += count
            val rms = sqrt(square / count).toFloat()
            voice.add(count, rms)
            withContext(Dispatchers.Main) { onLevel((rms * 8f).coerceIn(0f, 1f)) }
        }
    } finally {
        runCatching { if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop() }
        recorder.release()
    }
    require(voice.audible()) { "未检测到足够声音，请在本题重录" }
    val data = pcm.toByteArray()
    val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
    header.put("RIFF".toByteArray(Charsets.US_ASCII)).putInt(36 + data.size)
        .put("WAVEfmt ".toByteArray(Charsets.US_ASCII)).putInt(16).putShort(1.toShort()).putShort(1.toShort())
        .putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2).putShort(2.toShort()).putShort(16.toShort())
        .put("data".toByteArray(Charsets.US_ASCII)).putInt(data.size)
    header.array() + data
}

/** Keep the pointer handler stable while waveform and recording state recompose. */
@Composable
internal fun HoldPronunciationButton(
    enabled: Boolean, recording: Boolean, label: String,
    onStart: () -> AtomicBoolean?, onCancel: (AtomicBoolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val latestEnabled by rememberUpdatedState(enabled)
    val latestStart by rememberUpdatedState(onStart)
    val latestCancel by rememberUpdatedState(onCancel)
    val colors = MaterialTheme.colorScheme
    Box(
        modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(24.dp))
            .background(if (recording) colors.errorContainer else if (enabled) colors.primary else colors.surfaceVariant)
            .semantics { contentDescription = label; this.role = Role.Button }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    if (!latestEnabled) return@awaitEachGesture
                    down.consume()
                    val token = latestStart() ?: return@awaitEachGesture
                    var released = false
                    try {
                        val up = waitForUpOrCancellation()
                        if (up != null) {
                            up.consume()
                            token.set(true)
                            released = true
                        }
                    } finally {
                        if (!released) latestCancel(token)
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (recording) colors.onErrorContainer else if (enabled) colors.onPrimary else colors.onSurfaceVariant,
            style = MaterialTheme.typography.labelLarge)
    }
}

private enum class PronunciationAuditFilter { ALL, HIGH, LOW }

private enum class PronunciationTab(val label: String) {
    TRAIN("练习"), DEFERRED("已放弃"), ARCHIVE("已完成"), SUMMARY("总览"),
}

@Composable
internal fun PronunciationPoolDialog(onClose: () -> Unit) {
    val context = LocalContext.current.applicationContext
    var expressionMode by remember { mutableStateOf(false) }
    var store by remember { mutableStateOf<PronunciationStore?>(null) }
    var loadFailed by remember { mutableStateOf(false) }
    LaunchedEffect(context) {
        try { store = withContext(Dispatchers.IO) { PronunciationStore.open(context) } }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { loadFailed = true }
    }
    val opened = store
    if (expressionMode) ExpressionPronunciationDialog(onBackToWords = { expressionMode = false }, onClose = onClose)
    else if (opened != null) PronunciationPoolScreen(opened, onClose, onExpressions = { expressionMode = true })
    else AlertDialog(onDismissRequest = onClose, title = { Text(if (loadFailed) "发音记录读取失败" else "正在读取发音记录") },
        text = { Text(if (loadFailed) "本地文件保留，未重置。" else "录音和编号不会改变。") },
        confirmButton = { TextButton(onClick = onClose) { Text("返回") } })
}

@Composable
private fun PronunciationPoolScreen(store: PronunciationStore, onClose: () -> Unit, onExpressions: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val cloud = remember(context) { PronunciationCloud(context) }
    val googleVoice = remember(context) { ListeningNaturalVoice(context) }
    val prefs = remember(context) { context.getSharedPreferences("pronunciation_v1_settings", Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()
    var view by remember(store) { mutableStateOf<JSONObject?>(null) }
    var tab by remember { mutableStateOf(PronunciationTab.TRAIN) }
    var selected by remember { mutableIntStateOf(prefs.getInt("selected", 1)) }
    val drafts = remember(context) { context.getSharedPreferences("pronunciation_word_drafts_v1", Context.MODE_PRIVATE) }
    var gridExpanded by remember { mutableStateOf(false) }
    var searchOpen by remember { mutableStateOf(false) }
    var searchText by remember { mutableStateOf("") }
    var gridScrollTarget by remember { mutableStateOf<Int?>(null) }
    var autoReference by remember { mutableStateOf(prefs.getBoolean("reference", false)) }
    var useKk by remember { mutableStateOf(prefs.getBoolean("pronunciation_kk", false)) }
    var weakOnly by remember { mutableStateOf(false) }
    var settings by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf(false) }
    var audit by remember { mutableStateOf(false) }
    var threshold by remember { mutableIntStateOf(prefs.getInt("completion_threshold", 90).coerceIn(0, 100)) }
    var lowThreshold by remember { mutableIntStateOf(prefs.getInt("retry_threshold", 50).coerceIn(0, 100)) }
    var auditFilter by remember { mutableStateOf(PronunciationAuditFilter.ALL) }
    var independentRound by remember { mutableStateOf(false) }
    var retryIds by remember { mutableStateOf<Set<Int>?>(null) }
    var chosen by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var undoMembership by remember { mutableStateOf<Pair<Set<Int>, String>?>(null) }
    var comparison by remember { mutableStateOf<Pair<Int, String?>?>(null) }
    var comparisonSyncText by remember { mutableStateOf("") }
    var confirmRefill by remember { mutableStateOf(false) }
    var uploadReview by remember { mutableStateOf(false) }
    var uploadExcluded by remember { mutableStateOf<Set<String>>(emptySet()) }
    var busy by remember { mutableStateOf(false) }
    var exchangeJob by remember { mutableStateOf<Job?>(null) }
    var recording by remember { mutableStateOf(false) }
    var recordingJob by remember { mutableStateOf<Job?>(null) }
    var message by remember { mutableStateOf("") }
    var levels by remember { mutableStateOf(List(40) { 0f }) }
    var captureStop by remember { mutableStateOf<AtomicBoolean?>(null) }
    var referenceJob by remember { mutableStateOf<Job?>(null) }
    var referencePlaying by remember { mutableStateOf(false) }
    var playbackNotice by remember { mutableStateOf("") }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }

    LaunchedEffect(store) {
        store.changes.collect {
            view = withContext(Dispatchers.IO) { store.snapshot() }
        }
    }

    fun stopPlayback() {
        referenceJob?.cancel()
        referenceJob = null
        referencePlaying = false
        playbackNotice = ""
        val old = player
        player = null
        old?.release()
    }

    // One persisted preference, shared by the practice shortcut and settings.
    fun setAutoReference(enabled: Boolean) {
        if (autoReference == enabled) return
        autoReference = enabled
        prefs.edit().putBoolean("reference", enabled).apply()
        if (!enabled) stopPlayback()
    }

    fun abortCapture() {
        if (recording) message = "录音已中断，未自动跳题。"
        captureStop?.set(true)
        recordingJob?.cancel()
        stopPlayback()
    }

    DisposableEffect(lifecycle, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                abortCapture()
                exchangeJob?.cancel()
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            abortCapture()
        }
    }

    val root = view
    val active = remember(root) { root?.activeWords().orEmpty() }
    val deferred = remember(root) { root?.deferredWords().orEmpty() }
    val completed = remember(root) { root?.completedWords().orEmpty() }
    val batches = remember(root) { root?.batches().orEmpty().associateBy { it.getString("batch_id") } }
    val uploadedIds = remember(batches) { batches.values.filter { it.optBoolean("uploaded") }.mapTo(HashSet()) { it.getString("batch_id") } }
    val submitted = remember(root, uploadedIds) {
        root?.allAttempts().orEmpty().filter { (_, a) -> a.optString("batch_id") in uploadedIds }
    }
    val unsent = remember(root, uploadedIds) {
        root?.allAttempts().orEmpty().filter { (_, a) -> !a.withheld() && a.optString("batch_id") !in uploadedIds }
    }
    val awaiting = remember(submitted) { submitted.count { (_, a) -> a.optJSONObject("result") == null } }
    val unverifiable = remember(submitted) { submitted.count { (_, a) -> a.optJSONObject("result")?.optBoolean("provisional") == true } }
    val due = remember(completed) { completed.filter { it.retestDue(System.currentTimeMillis()) } }
    val grid = remember(tab, weakOnly, active, deferred, completed, retryIds) { when (tab) {
        PronunciationTab.TRAIN -> if (retryIds != null) retryIds.orEmpty().mapNotNull(active.associateBy { it.wordId() }::get)
            else if (weakOnly) active.filter { it.needsIndependentPractice() } else active
        PronunciationTab.ARCHIVE -> completed
        PronunciationTab.DEFERRED -> deferred
        PronunciationTab.SUMMARY -> emptyList()
    } }
    val stages = remember(root, grid) { grid.associate { it.wordId() to (root?.practiceStage(it) ?: "new") } }
    val counts = remember(stages) { stages.values.groupingBy { it }.eachCount() }
    val current = grid.firstOrNull { it.wordId() == selected }
    val gridState = rememberLazyGridState()
    val draftKey = current?.let { (if (tab == PronunciationTab.ARCHIVE) "retest_" else "word_") + it.wordId() }
    var transcript by remember(draftKey) {
        mutableStateOf(draftKey?.let { key ->
            drafts.getString(key, null) ?: (if (tab == PronunciationTab.ARCHIVE) current?.latestRetest() else current?.latest())
                ?.optString("transcript").orEmpty()
        }.orEmpty())
    }
    fun saveDraft(value: String) {
        transcript = value.take(500)
        draftKey?.let { drafts.edit().putString(it, transcript).apply() }
    }
    val canExpandGrid by rememberUpdatedState(!gridExpanded && !busy && !recording)
    val gridExpansion = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (canExpandGrid && available.y < -8f) {
                    gridExpanded = true
                }
                return Offset.Zero
            }
        }
    }
    LaunchedEffect(grid, gridScrollTarget) {
        val id = gridScrollTarget ?: return@LaunchedEffect
        val index = grid.indexOfFirst { it.wordId() == id }
        if (index >= 0) {
            gridState.scrollToItem(index)
            gridScrollTarget = null
        }
    }
    val canCapture = current != null && (tab == PronunciationTab.TRAIN || tab == PronunciationTab.ARCHIVE)
    var archiveRetest by remember { mutableStateOf(false) }

    fun select(id: Int) {
        if (selected == id) return
        stopPlayback()
        focus.clearFocus()
        keyboard?.hide()
        selected = id
        if (tab == PronunciationTab.TRAIN) prefs.edit().putInt("selected", id).apply()
        archiveRetest = false
        levels = List(40) { 0f }
    }

    LaunchedEffect(root, tab, weakOnly, retryIds, busy, recording) {
        if (!busy && !recording && grid.isNotEmpty() && current == null) {
            select(if (tab == PronunciationTab.ARCHIVE) grid.last().wordId() else grid.first().wordId())
        }
    }

    fun switchTab(target: PronunciationTab) {
        if (recording || busy || target == tab) return
        stopPlayback()
        tab = target
        independentRound = false; retryIds = null
        gridExpanded = false
        history = false
        archiveRetest = false
        select(when (target) {
            PronunciationTab.TRAIN -> prefs.getInt("selected", 0)
            PronunciationTab.ARCHIVE -> completed.lastOrNull()?.wordId() ?: 0
            PronunciationTab.DEFERRED -> deferred.firstOrNull()?.wordId() ?: 0
            PronunciationTab.SUMMARY -> 0
        })
        scope.launch { gridState.scrollToItem(0) }
    }

    fun playMedia(error: String, referenceWord: Int? = null, setSource: (MediaPlayer) -> Unit) {
        fun fail() {
            stopPlayback()
            playbackNotice = error
        }
        try {
            val media = MediaPlayer()
            player = media
            setSource(media)
            media.setOnPreparedListener { prepared ->
                if (player === prepared && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    runCatching { prepared.start() }.onSuccess {
                        playbackNotice = ""
                        if (referenceWord != null) {
                            prefs.edit().putLong("reference_at_$referenceWord", System.currentTimeMillis()).apply()
                        }
                    }.onFailure { fail() }
                } else if (player === prepared) stopPlayback()
            }
            media.setOnCompletionListener { if (player === it) stopPlayback() }
            media.setOnErrorListener { failed, _, _ -> if (player === failed) fail(); true }
            media.prepareAsync()
        } catch (_: Exception) { fail() }
    }

    fun playReference(word: JSONObject) {
        if (recording || busy || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        stopPlayback()
        referencePlaying = true
        playbackNotice = "正在读取 Google 发音…"
        referenceJob = scope.launch {
            val file = try { withTimeoutOrNull(8_000L) { googleVoice.cachedOrDownload(word.wordText()) } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
            referenceJob = null
            if (file == null) {
                referencePlaying = false
                playbackNotice = "Google 发音未缓存或暂不可用，可继续录音。"
            } else {
                playMedia("Google 发音播放失败", word.wordId()) { it.setDataSource(file.absolutePath) }
            }
        }
    }

    fun playPhone(word: JSONObject, id: String) {
        if (recording || busy || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        stopPlayback()
        referencePlaying = true
        playMedia("音素示范播放失败", word.wordId()) { media ->
            context.assets.openFd("pronunciation-phones/$id.ogg").use { src ->
                media.setDataSource(src.fileDescriptor, src.startOffset, src.length)
            }
        }
    }

    LaunchedEffect(current?.wordId(), autoReference, tab, independentRound) {
        val word = current
        if (word != null && autoReference && !independentRound && tab == PronunciationTab.TRAIN && !recording) playReference(word)
    }

    fun moveForward(wrap: Boolean, onlyUnrecorded: Boolean = false) {
        // A recording intentionally kept only on the phone still counts as recorded.
        val unrecordedIds = if (onlyUnrecorded) grid.filter { it.attempts().isEmpty() }.mapTo(HashSet()) { it.wordId() }
            else emptySet()
        val move = findPronunciationGridMove(grid.map { it.wordId() }, selected, wrap) { id ->
            !onlyUnrecorded || id in unrecordedIds
        }
        if (move == null) {
            message = when {
                onlyUnrecorded -> "本组没有其他未录词，可查看录音或继续重录。"
                !wrap -> message + " · 已到本组末尾"
                else -> "本组没有其他词。"
            }
            return
        }
        select(move.wordId)
        if (move.wrapped) message = if (onlyUnrecorded) "已从本组开头找到未录词。" else "已返回本组开头。"
        scope.launch { gridState.scrollToItem(move.index) }
    }

    fun startRecording(): AtomicBoolean? {
        val word = current ?: return null
        if (recording || busy || referencePlaying || !canCapture || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return null
        if (tab == PronunciationTab.ARCHIVE && !archiveRetest) return null
        val id = word.wordId()
        val note = transcript
        focus.clearFocus()
        keyboard?.hide()
        val isRetest = tab == PronunciationTab.ARCHIVE
        val hadReference = heardRecentReference(System.currentTimeMillis(), prefs.getLong("reference_at_" + id, 0))
        val stop = AtomicBoolean(false)
        stopPlayback()
        captureStop = stop
        recording = true
        message = ""
        levels = List(40) { 0f }
        recordingJob = scope.launch {
            var saved = false
            try {
                val wav = recordPronunciation(stop) { level -> levels = levels.drop(1) + level }
                // The existing eight-second safety cap must not advance while still held.
                while (!stop.get()) delay(20)
                currentCoroutineContext().ensureActive()
                if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@launch
                withContext(Dispatchers.IO) {
                    currentCoroutineContext().ensureActive()
                    store.addAttempt(id, note, hadReference, wav, isRetest)
                }
                message = "已保存 #" + id + if (isRetest) " 复测" else ""
                saved = true
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { message = "未保存：" + (e.message ?: "录音失败") }
            finally { recording = false; captureStop = null }
            if (saved && !isRetest && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                if (independentRound && grid.lastOrNull()?.wordId() == id) {
                    switchTab(PronunciationTab.SUMMARY)
                    message = "已到本组末尾 · 录音保存在本机，上传后可同步分析"
                } else moveForward(wrap = false)
            }
        }
        return stop
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        message = if (granted) "麦克风已授权，请重新按住录音。"
            else "未授权麦克风。可在系统应用权限中允许后重试。"
    }

    fun playAttempt(attempt: JSONObject) {
        if (recording || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        stopPlayback()
        val file = store.audioFile(attempt.getString("attempt_id"))
        if (!file.isFile) {
            playbackNotice = "本地录音不可用"
            return
        }
        playMedia("录音回听失败") { it.setDataSource(file.absolutePath) }
    }

    fun changeMembership(ids: Set<Int>, target: String, previous: String = "active", allowUndo: Boolean = true) {
        if (busy || recording || ids.isEmpty()) return
        busy = true
        stopPlayback()
        scope.launch {
            try {
                view = withContext(Dispatchers.IO) { store.setMembership(ids, target) }
                undoMembership = if (allowUndo) ids to previous else null
                chosen = chosen - ids
                message = "已处理 ${ids.size} 词，原编号和录音保留。"
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { message = "归档失败：" + (e.message ?: "无法保存") }
            finally { busy = false }
        }
    }

    fun retryReviewed(ids: Set<Int>) {
        if (busy || recording) return
        val eligible = active.filter { it.wordId() in ids }
        if (eligible.isEmpty()) return
        stopPlayback()
        audit = false
        chosen = emptySet()
        weakOnly = false
        independentRound = false
        retryIds = eligible.map { it.wordId() }.toSet()
        select(eligible.first().wordId())
        gridExpanded = false
        scope.launch { gridState.scrollToItem(0) }
        message = "重读 " + eligible.size + " 词 · 原录音和评分保留在历史"
    }

    fun openComparison(word: JSONObject, attempt: JSONObject?) {
        stopPlayback()
        comparisonSyncText = ""
        comparison = word.wordId() to attempt?.getString("attempt_id")
        history = false
    }

    fun syncAnalysis(batchId: String? = null) {
        if (busy || recording) return
        busy = true
        if (batchId != null) comparisonSyncText = "正在同步本批听辨…"
        exchangeJob = scope.launch {
            try {
                message = cloud.pull(store, requestedBatchId = batchId)
                if (batchId != null) comparisonSyncText = message
            } catch (e: CancellationException) {
                message = "停止同步。已导入结果保留。"
                if (batchId != null) comparisonSyncText = message
                throw e
            } catch (e: Exception) {
                message = "同步失败：" + (e.message ?: "未知错误")
                if (batchId != null) comparisonSyncText = message
            } finally {
                exchangeJob = null
                busy = false
            }
        }
    }

    Dialog(onDismissRequest = { if (!busy && !recording) onClose() },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false,
            decorFitsSystemWindows = false)) {
        Scaffold(topBar = {
            Column(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("发音消消乐", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = {
                        stopPlayback()
                        searchText = ""
                        searchOpen = true
                    }, enabled = !busy && !recording) { Text("搜索") }
                    TextButton(onClick = { settings = true }, enabled = !busy && !recording) { Text("设置") }
                    TextButton(onClick = {
                        if (busy) exchangeJob?.cancel() else onClose()
                    }, enabled = !recording && (!busy || exchangeJob != null)) { Text(if (busy) "停止" else "返回") }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    FilterChip(selected = true, enabled = !busy && !recording, onClick = {}, label = { Text("单词") })
                    FilterChip(selected = false, enabled = !busy && !recording, onClick = {
                        stopPlayback()
                        onExpressions()
                    }, label = { Text("句子 / 短语") })
                }
                Row(Modifier.fillMaxWidth().padding(bottom = 8.dp)
                    .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(12.dp)).padding(3.dp)) {
                    for (entry in PronunciationTab.entries) {
                        val count = when (entry) {
                            PronunciationTab.TRAIN -> " " + active.size
                            PronunciationTab.DEFERRED -> " " + deferred.size
                            PronunciationTab.ARCHIVE -> " " + completed.size
                            PronunciationTab.SUMMARY -> ""
                        }
                        val activeTab = entry == tab
                        Box(Modifier.weight(if (entry == PronunciationTab.SUMMARY) .7f else 1f)
                            .heightIn(min = 40.dp).clip(RoundedCornerShape(9.dp))
                            .background(if (activeTab) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                            .clickable(enabled = !busy && !recording, role = Role.Tab) { switchTab(entry) }
                            .semantics { this.selected = activeTab }, contentAlignment = Alignment.Center) {
                            Text(entry.label + count, style = MaterialTheme.typography.labelLarge,
                                color = if (activeTab) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }, bottomBar = {
            if (!gridExpanded || tab == PronunciationTab.SUMMARY) Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(horizontal = 12.dp)) {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                val queue = listOfNotNull(
                    if (unsent.isNotEmpty()) "待传 " + unsent.size else null,
                    if (awaiting > 0) "待分析 " + awaiting else null,
                    if (unverifiable > 0) "待核实 " + unverifiable else null,
                ).joinToString(" · ")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val info = listOf(queue, playbackNotice.ifBlank { message }).filter { it.isNotBlank() }.joinToString("\n")
                    Text(info.ifBlank { if (submitted.isEmpty()) "本机练习" else "已上传 " + submitted.size + " 条" },
                        modifier = Modifier.weight(1f).heightIn(max = 72.dp).verticalScroll(rememberScrollState()),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (undoMembership != null) TextButton(enabled = !busy && !recording, onClick = {
                        undoMembership?.let { (ids, previous) -> changeMembership(ids, previous, allowUndo = false) }
                    }) { Text("撤销") }
                    TextButton(enabled = !busy && !recording && unsent.isNotEmpty(), onClick = {
                        uploadExcluded = emptySet()
                        uploadReview = true
                    }) { Text("上传") }
                    TextButton(enabled = !busy && !recording && uploadedIds.isNotEmpty(),
                        onClick = { syncAnalysis() }) { Text("同步分析") }
                }
            }
        }) { padding ->
            Column(Modifier.fillMaxSize().padding(padding)
                .then(if (gridExpanded) Modifier.navigationBarsPadding() else Modifier)
                .padding(horizontal = 12.dp)) {
                if (root == null) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                } else if (tab == PronunciationTab.SUMMARY) {
                    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        item {
                            PronunciationDashboard(active, submitted, !busy && !recording,
                                recent = { id -> heardRecentReference(System.currentTimeMillis(), prefs.getLong("reference_at_" + id, 0)) },
                                train = { ids ->
                                    switchTab(PronunciationTab.TRAIN)
                                    weakOnly = false
                                    independentRound = true
                                    retryIds = ids.toSet()
                                    select(ids.first())
                                    message = "独立练习 · 暂停自动示范"
                                }, inspect = ::openComparison)
                        }
                        item {
                            Text("累计人工完成 / 旧版归档 " + completed.size + " 词", style = MaterialTheme.typography.titleMedium)
                            Text("练习池 ${active.size} 词 · 目标容量 $POOL_SIZE")
                            Text("已放弃 ${deferred.size} 词 · 不占练习位")
                            if (active.size > POOL_SIZE) Text("词条回到练习池后暂多 ${active.size - POOL_SIZE} 词，原编号和录音均保留。")
                            if (active.size < POOL_SIZE) {
                                Text("空余 ${POOL_SIZE - active.size} 个练习位，同步分析不会补词。")
                                OutlinedButton(enabled = !busy && !recording, onClick = { confirmRefill = true }) {
                                    Text("手动补词")
                                }
                            }
                            val independent = submitted.count { (w, a) ->
                                val sample = w.voiceSample(a)
                                sample != null && sample.passed && !sample.assisted && !a.optBoolean("retest")
                            }
                            val retests = submitted.filter { (_, a) -> a.optBoolean("retest") && a.optJSONObject("result") != null }
                            Text("有原音依据的独立达标记录 " + independent + " 次")
                            Text("已分析复测 " + retests.size + " 次 · 到期 " + due.size + " 词")
                            if (due.isNotEmpty()) TextButton(onClick = {
                                switchTab(PronunciationTab.ARCHIVE)
                                select(due.first().wordId())
                                archiveRetest = true
                            }, enabled = !busy) { Text("做一题到期复测") }
                            TextButton(onClick = { weakOnly = true; switchTab(PronunciationTab.TRAIN) }, enabled = !busy) {
                                Text("练习弱点词")
                            }
                        }
                        items(batches.values.filter { it.has("summary") }.asReversed(), key = { it.getString("batch_id") }) { batch ->
                            Column {
                                Text("批次 " + batch.getString("batch_id").take(8), style = MaterialTheme.typography.titleSmall)
                                Text(batch.optString("summary"))
                                Text(batch.optString("reinforcement"))
                            }
                        }
                    }
                } else {
                    BoxWithConstraints(Modifier.fillMaxSize()) {
                        // Keep the numbered grid on this screen, even with larger text or a visible IME.
                        val cardLimit = (maxHeight - 108.dp).coerceAtLeast(maxHeight * .65f)
                        Column(Modifier.fillMaxSize()) {
                            val word = current
                            if (!gridExpanded && word != null) key(word.wordId(), tab) {
                                val lastRetest = word.latestRetest()
                                val latest = word.latest() ?: word.attempts().lastOrNull { it.withheld() && !it.optBoolean("retest") }
                                val attempt = if (tab == PronunciationTab.ARCHIVE) lastRetest ?: latest else latest
                                val result = attempt?.optJSONObject("result")
                                val stage = stages[word.wordId()] ?: "new"
                                val ready = !busy && !recording
                                Surface(Modifier.fillMaxWidth().heightIn(max = cardLimit), shape = RoundedCornerShape(16.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainer) {
                                    Column(Modifier.practiceCardScroll().padding(horizontal = 10.dp, vertical = 6.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        val hideHints = independentRound || archiveRetest
                                        if (hideHints) {
                                            Text(word.wordText(), style = MaterialTheme.typography.headlineSmall)
                                            Text(if (heardRecentReference(System.currentTimeMillis(), prefs.getLong("reference_at_" + word.wordId(), 0)))
                                                "刚听过示范，本次按跟读记录" else "先自己读 · 示例和上次反馈已隐藏")
                                        } else {
                                            PronunciationHeading(word.wordId(), word.wordText(), stage, ready, score = result?.numericPronunciationScore()) { history = true }
                                            PronunciationComparisonStrip(word = word.wordText(),
                                                heard = parsePronunciationHeard(result?.optJSONObject("heard")), enabled = ready,
                                                useKk = useKk,
                                                onNotation = { useKk = !useKk; prefs.edit().putBoolean("pronunciation_kk", useKk).apply() },
                                                playStandard = { playReference(word) },
                                                playOriginal = if (attempt != null) ({ playAttempt(attempt) }) else null,
                                                playPhone = { playPhone(word, it) },
                                                onOpen = { openComparison(word, attempt) })
                                        }
                                        if (tab == PronunciationTab.DEFERRED) {
                                            Text("录音可照常上传、同步分析。放回时不挤掉其他词。", style = MaterialTheme.typography.bodySmall)
                                            Row {
                                                TextButton(onClick = { changeMembership(setOf(word.wordId()), "active", "deferred") }, enabled = ready) { Text("放回练习") }
                                                TextButton(onClick = { changeMembership(setOf(word.wordId()), "completed", "deferred") }, enabled = ready) { Text("已完成") }
                                            }
                                        }
                                        if (tab == PronunciationTab.ARCHIVE && !archiveRetest) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Text(if (word.wordId() in due.map { it.wordId() }) "可复测" else if (lastRetest == null) "尚未复测"
                                                    else "上次复测：" + pronunciationStageLabel(root.pronunciationStageFor(lastRetest)),
                                                    modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                                                TextButton(onClick = { archiveRetest = true }, enabled = !busy) { Text("复测") }
                                                TextButton(onClick = { changeMembership(setOf(word.wordId()), "active", "completed") }, enabled = ready) { Text("恢复") }
                                            }
                                        }
                                        if (tab == PronunciationTab.TRAIN || archiveRetest) {
                                            PronunciationInput(transcript, ::saveDraft, ready, recording, levels)
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                HoldPronunciationButton(
                                                    enabled = !busy && !recording && !referencePlaying && canCapture,
                                                    recording = recording,
                                                    label = when {
                                                        recording -> "松开保存"
                                                        archiveRetest -> "按住复测"
                                                        attempt != null -> "按住重读"
                                                        else -> "按住说话"
                                                    },
                                                    onStart = {
                                                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                                            startRecording()
                                                        } else {
                                                            permission.launch(Manifest.permission.RECORD_AUDIO)
                                                            null
                                                        }
                                                    },
                                                    onCancel = { token -> if (captureStop === token) abortCapture() },
                                                    modifier = Modifier.weight(1f),
                                                )
                                                OutlinedButton(enabled = !busy, onClick = {
                                                    if (recording) abortCapture()
                                                    else if (archiveRetest) archiveRetest = false else moveForward(wrap = true)
                                                }) { Text(if (recording || archiveRetest) "取消" else "下一词") }
                                                if (tab == PronunciationTab.TRAIN) {
                                                    TextButton(onClick = { moveForward(wrap = true) }, enabled = ready) { Text("跳过") }
                                                }
                                            }
                                        }
                                        if (tab == PronunciationTab.TRAIN && !recording) {
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                TextButton(onClick = { changeMembership(setOf(word.wordId()), "completed") }, enabled = ready) { Text("移入已完成") }
                                                TextButton(onClick = { changeMembership(setOf(word.wordId()), "deferred") }, enabled = ready) { Text("移入已放弃") }
                                            }
                                        }
                                        if (!hideHints) PronunciationFeedback(pronunciationFeedback(result), compact = cardLimit < 340.dp)
                                    }
                                }
                            } else if (grid.isEmpty()) {
                                Text(when {
                                    tab == PronunciationTab.ARCHIVE -> "暂无已完成词"
                                    tab == PronunciationTab.DEFERRED -> "暂无已放弃词"
                                    weakOnly -> "暂无待练弱点词"
                                    else -> "训练池暂无词"
                                })
                            }
                            if (tab == PronunciationTab.TRAIN) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    // Blind reading switches off only automatic reference audio.
                                    // Manual examples are still available and retain the assisted-reading flag.
                                    FilterChip(
                                        selected = autoReference && !independentRound,
                                        enabled = !busy && !recording && !independentRound,
                                        onClick = { setAutoReference(!autoReference) },
                                        label = {
                                            Text(when {
                                                independentRound -> "独立练习 · 自动朗读关"
                                                autoReference -> "自动朗读：开"
                                                else -> "自动朗读：关"
                                            })
                                        },
                                    )
                                    Spacer(Modifier.weight(1f))
                                    TextButton(enabled = !busy && !recording, onClick = { chosen = emptySet(); auditFilter = PronunciationAuditFilter.ALL; audit = true }) {
                                        Text("批量审核")
                                    }
                                }
                            }
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                PronunciationLegend(counts, Modifier.weight(1f).heightIn(min = 36.dp), stages[selected])
                                if (tab == PronunciationTab.TRAIN) {
                                    if (retryIds != null) {
                                        TextButton(onClick = { independentRound = false; retryIds = null }, enabled = !recording && !busy) {
                                            Text(if (independentRound) "退出独立练习" else "退出重读 " + grid.size + " 词")
                                        }
                                    } else {
                                        if (!weakOnly) TextButton(onClick = { moveForward(wrap = true, onlyUnrecorded = true) },
                                            enabled = !recording && !busy && grid.isNotEmpty()) { Text("找未录") }
                                        FilterChip(selected = weakOnly, onClick = { weakOnly = !weakOnly },
                                            enabled = !recording && !busy, label = { Text("只练弱点") })
                                    }
                                }
                            }
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(if (gridExpanded) "词库 · " + grid.size + " 词" else "上滑展开词库", Modifier.weight(1f),
                                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                TextButton(enabled = !busy && !recording, onClick = {
                                    focus.clearFocus()
                                    keyboard?.hide()
                                    gridExpanded = !gridExpanded
                                    if (!gridExpanded) gridScrollTarget = selected
                                }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                                    Text(if (gridExpanded) "收起 ↓" else "展开 ↑")
                                }
                            }
                            LazyVerticalGrid(columns = GridCells.Adaptive(56.dp), modifier = Modifier.weight(1f).nestedScroll(gridExpansion),
                                state = gridState, horizontalArrangement = Arrangement.spacedBy(5.dp),
                                verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                items(grid, key = { it.wordId() }) { cell ->
                                    val stage = stages[cell.wordId()] ?: "new"
                                    val label = "#" + cell.wordId() + " " + cell.wordText() + " " + pronunciationStageLabel(stage)
                                    PronunciationCell(cell.wordId(), stage, selected == cell.wordId(), label, !recording && !busy,
                                        score = cell.wordScore(), word = cell.wordText()) {
                                        select(cell.wordId())
                                        gridExpanded = false
                                        gridScrollTarget = cell.wordId()
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (searchOpen) {
        val query = searchText.trim().removePrefix("#").trim()
        val matches = remember(active, deferred, completed, query) {
            (active.map { PronunciationTab.TRAIN to it } +
                deferred.map { PronunciationTab.DEFERRED to it } +
                completed.map { PronunciationTab.ARCHIVE to it })
                .filter { (_, word) -> query.isEmpty() || word.wordText().contains(query, ignoreCase = true) ||
                    word.wordId().toString() == query }
                .sortedWith(compareBy<Pair<PronunciationTab, JSONObject>> {
                    if (it.second.wordText().equals(query, ignoreCase = true) || it.second.wordId().toString() == query) 0 else 1
                }.thenBy { it.second.wordId() })
        }
        AlertDialog(onDismissRequest = { searchOpen = false }, title = { Text("搜索单词 / 编号") },
            text = {
                Column {
                    OutlinedTextField(value = searchText, onValueChange = { searchText = it }, singleLine = true,
                        label = { Text("英文单词或编号") }, modifier = Modifier.fillMaxWidth())
                    Text("找到 " + matches.size + " 词", style = MaterialTheme.typography.labelSmall)
                    LazyColumn(Modifier.heightIn(max = 400.dp)) {
                        items(matches, key = { it.second.wordId() }) { (targetTab, word) ->
                            Row(Modifier.fillMaxWidth().clickable {
                                searchOpen = false
                                stopPlayback()
                                if (tab != targetTab) switchTab(targetTab)
                                independentRound = false; retryIds = null
                                weakOnly = false
                                gridExpanded = false
                                select(word.wordId())
                                gridScrollTarget = word.wordId()
                            }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("#" + word.wordId() + "  " + word.wordText())
                                    Text(targetTab.label, style = MaterialTheme.typography.labelSmall)
                                }
                                PronunciationBadge(root?.practiceStage(word) ?: "new", word.wordScore())
                            }
                            HorizontalDivider()
                        }
                        if (matches.isEmpty()) item { Text("没有匹配的单词") }
                    }
                }
            }, confirmButton = { TextButton(onClick = { searchOpen = false }) { Text("关闭") } })
    }
    if (confirmRefill) AlertDialog(onDismissRequest = { confirmRefill = false },
        title = { Text("补充新单词？") },
        text = { Text("从本机候选和 NGSL 词表补入最多 ${(POOL_SIZE - active.size).coerceAtLeast(0)} 个新词。已有编号、录音和评分不变。") },
        confirmButton = {
            TextButton(enabled = !busy && !recording, onClick = {
                confirmRefill = false
                stopPlayback()
                busy = true
                exchangeJob = scope.launch {
                    try {
                        val count = cloud.refillOnRequest(store)
                        message = if (count > 0) "已补入 $count 个新词" else "没有可补充的新词"
                    } catch (e: CancellationException) {
                        message = "已停止补词。"
                        throw e
                    } catch (e: Exception) {
                        message = "补词失败：" + (e.message ?: "未知错误")
                    } finally {
                        exchangeJob = null
                        busy = false
                    }
                }
            }) { Text("确认补词") }
        },
        dismissButton = { TextButton(onClick = { confirmRefill = false }) { Text("取消") } })
    if (settings) AlertDialog(onDismissRequest = { settings = false }, title = { Text("练习设置") },
        text = {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(autoReference, onCheckedChange = ::setAutoReference)
                    Text("自动朗读 Google 标准发音")
                }
                Text("打开：切换单词时自动播放；关闭：盲读，仍可手动播放示范。听过本词示范后 10 分钟内录音仍计跟读。",
                    style = MaterialTheme.typography.bodySmall)
                if (independentRound) Text("独立练习中暂停自动朗读；退出后恢复上述设置。",
                    style = MaterialTheme.typography.bodySmall)
                Text("按住录音，松开保存；练习中保存成功后自动前进，末尾停止。", style = MaterialTheme.typography.bodySmall)
            }
        }, confirmButton = { TextButton(onClick = { settings = false }) { Text("完成") } })
    if (audit) {
        val reviewed = active.filter { it.latest()?.optJSONObject("result") != null }
            .sortedWith(compareByDescending<JSONObject> { it.wordScore() ?: -1 }.thenBy { it.wordId() })
        val high = reviewed.filter { it.wordScore()?.let { score -> score >= threshold } == true }
        val low = reviewed.filter { it.wordScore()?.let { score -> score < lowThreshold } == true }
            .sortedWith(compareBy<JSONObject> { it.wordScore() ?: 101 }.thenBy { it.wordId() })
        val visible = when (auditFilter) {
            PronunciationAuditFilter.ALL -> reviewed
            PronunciationAuditFilter.HIGH -> high
            PronunciationAuditFilter.LOW -> low
        }
        val visibleIds = visible.map { it.wordId() }.toSet()
        val selectedIds = chosen.intersect(visibleIds)
        AlertDialog(onDismissRequest = { if (!busy) { audit = false; stopPlayback() } },
            title = { Text("审核 · " + visible.size + "/" + reviewed.size + " 词 · 已选 " + selectedIds.size) },
            text = {
                Column {
                    Text("高分 ≥ $threshold · " + high.size + " 词", style = MaterialTheme.typography.labelLarge)
                    Slider(value = threshold.toFloat(), onValueChange = {
                        threshold = it.toInt()
                        auditFilter = PronunciationAuditFilter.HIGH
                        chosen = emptySet()
                        prefs.edit().putInt("completion_threshold", threshold).apply()
                    }, valueRange = 0f..100f, steps = 99, enabled = !busy)
                    Text("低分 < $lowThreshold · " + low.size + " 词", style = MaterialTheme.typography.labelLarge)
                    Slider(value = lowThreshold.toFloat(), onValueChange = {
                        lowThreshold = it.toInt()
                        auditFilter = PronunciationAuditFilter.LOW
                        chosen = emptySet()
                        prefs.edit().putInt("retry_threshold", lowThreshold).apply()
                    }, valueRange = 0f..100f, steps = 99, enabled = !busy)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for ((filter, label) in listOf(PronunciationAuditFilter.ALL to "全部",
                            PronunciationAuditFilter.HIGH to "高分", PronunciationAuditFilter.LOW to "低分")) {
                            FilterChip(selected = auditFilter == filter, enabled = !busy,
                                onClick = { auditFilter = filter; chosen = emptySet() }, label = { Text(label) })
                        }
                    }
                    Row {
                        TextButton(enabled = !busy && visibleIds.isNotEmpty(), onClick = { chosen = visibleIds }) { Text("全选当前") }
                        TextButton(enabled = !busy, onClick = { chosen = emptySet() }) { Text("清空") }
                    }
                    key(auditFilter) {
                        LazyColumn(Modifier.weight(1f, fill = false).heightIn(max = 360.dp)) {
                            items(visible, key = { it.wordId() }) { word ->
                                val attempt = word.latest()
                                val result = attempt?.optJSONObject("result")
                                Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Checkbox(word.wordId() in selectedIds, enabled = !busy, onCheckedChange = { checked ->
                                            chosen = if (checked) selectedIds + word.wordId() else selectedIds - word.wordId()
                                        })
                                        Column(Modifier.weight(1f)) {
                                            Text("#" + word.wordId() + " " + word.wordText())
                                            PronunciationBadge(root?.practiceStage(word) ?: "new", word.wordScore())
                                        }
                                        if (attempt != null) TextButton(enabled = !busy, onClick = { playAttempt(attempt) },
                                            contentPadding = PaddingValues(horizontal = 4.dp)) { Text("回听") }
                                        TextButton(enabled = !busy, onClick = { retryReviewed(setOf(word.wordId())) },
                                            contentPadding = PaddingValues(horizontal = 4.dp)) { Text("重读") }
                                    }
                                    PronunciationFeedback(pronunciationFeedback(result), compact = true)
                                }
                            }
                            if (visible.isEmpty()) item {
                                Text(if (reviewed.isEmpty()) "尚无 AI 分析结果" else "没有符合当前筛选的词")
                            }
                        }
                    }
                    Row {
                        TextButton(enabled = !busy && selectedIds.isNotEmpty(), onClick = {
                            retryReviewed(selectedIds)
                        }) { Text("重读所选 (" + selectedIds.size + ")") }
                        TextButton(enabled = !busy && selectedIds.isNotEmpty(), onClick = {
                            changeMembership(selectedIds, "deferred")
                        }) { Text("放弃所选 (" + selectedIds.size + ")") }
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = !busy && selectedIds.isNotEmpty(), onClick = {
                    changeMembership(selectedIds, "completed")
                }) { Text("移入已完成 (" + selectedIds.size + ")") }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { audit = false; stopPlayback() }) { Text("关闭") } })
    }
    val historyWord = current
    if (history && historyWord != null && root != null) AlertDialog(onDismissRequest = { history = false; stopPlayback() },
        title = { Text("#" + historyWord.wordId() + " " + historyWord.wordText() + " · 历史") },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(historyWord.attempts().asReversed(), key = { it.getString("attempt_id") }) { attempt ->
                    val result = attempt.optJSONObject("result")
                    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(result?.numericPronunciationScore()?.let { "$it 分" } ?: pronunciationStageLabel(root.pronunciationStageFor(attempt)), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                            TextButton(onClick = { playAttempt(attempt) }, enabled = !busy) { Text("回听") }
                            TextButton(onClick = { openComparison(historyWord, attempt) }, enabled = !busy) { Text("对照") }
                        }
                        val whenLocal = runCatching { Instant.parse(attempt.getString("created_at")).atZone(java.time.ZoneId.systemDefault())
                            .toLocalDateTime().toString().take(16).replace('T', ' ') }.getOrDefault("")
                        Text(listOf(whenLocal, if (attempt.optBoolean("retest")) "复测" else "练习",
                            if (attempt.optBoolean("reference_played")) "听过参考音" else "未听参考音").joinToString(" · "),
                            style = MaterialTheme.typography.labelSmall)
                        if (attempt.optString("transcript").isNotBlank()) Text("输入法：" + attempt.optString("transcript"))
                        if (result != null) {
                            Text(pronunciationFeedback(result))
                            if (result.optString("status") == "green" && result.optString("evidence").isBlank()) Text("旧版判定，未附可核对依据")
                        }
                        if (attempt.optString("batch_id").isBlank()) TextButton(enabled = !busy, onClick = {
                            busy = true
                            scope.launch {
                                try { withContext(Dispatchers.IO) { store.setWithheld(attempt.getString("attempt_id"), !attempt.withheld()) } }
                                catch (e: CancellationException) { throw e }
                                catch (e: Exception) { message = "更改失败：" + (e.message ?: "") }
                                finally { busy = false }
                            }
                        }) { Text(if (attempt.withheld()) "恢复待上传" else "仅留本机") }
                    }
                }
                if (historyWord.attempts().isEmpty()) item { Text("暂无录音") }
            }
        }, confirmButton = { TextButton(onClick = { history = false; stopPlayback() }) { Text("关闭") } })
    comparison?.let { (wordId, attemptId) ->
        val word = root?.words()?.firstOrNull { it.wordId() == wordId }
        if (word != null) {
            val attempt = word.attempts().firstOrNull { it.optString("attempt_id") == attemptId }
            val result = attempt?.optJSONObject("result")
            val heard = parsePronunciationHeard(result?.optJSONObject("heard"))
            val batchId = attempt?.optString("batch_id").orEmpty()
            PronunciationComparisonDialog(
                word = word.wordText(),
                attemptLabel = if (attempt == null) "本题尚未录音" else
                    (if (attempt.optBoolean("retest")) "复测" else "练习") + " · " + pronunciationStageLabel(root.pronunciationStageFor(attempt)),
                heard = heard, onClose = { comparison = null; stopPlayback() },
                useKk = useKk,
                onNotation = { useKk = !useKk; prefs.edit().putBoolean("pronunciation_kk", useKk).apply() },
                playStandard = { playReference(word) },
                playOriginal = if (attempt != null) ({ playAttempt(attempt) }) else null,
                playPhone = { playPhone(word, it) },
                playbackNotice = playbackNotice,
                syncThisBatch = if (batchId in uploadedIds) ({ syncAnalysis(batchId) }) else null,
                syncText = comparisonSyncText,
                busy = busy,
            )
        }
    }
    if (uploadReview) {
        val frozenBatches = unsent.filter { (_, a) -> a.optString("batch_id").isNotBlank() }
            .groupBy { (_, a) -> a.optString("batch_id") }
            .mapValues { (_, rows) -> rows.mapTo(HashSet()) { it.second.getString("attempt_id") } }
        val included = unsent.map { it.second.getString("attempt_id") }.filterNot { it in uploadExcluded }.toSet()
        AlertDialog(onDismissRequest = { uploadReview = false; stopPlayback() }, title = { Text("上传 " + included.size + " 条到私有 English") },
            text = {
                Column {
                    Text("包含原始录音及可选文字，Git 历史可能保留。取消勾选只影响本次；续传以整批为单位，不撤回已写分包。")
                    LazyColumn(Modifier.heightIn(max = 320.dp)) {
                        items(unsent, key = { it.second.getString("attempt_id") }) { (word, attempt) ->
                            val id = attempt.getString("attempt_id")
                            val frozenBatch = attempt.optString("batch_id")
                            val frozen = frozenBatches[frozenBatch]
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(id in included, onCheckedChange = { check ->
                                    val group = frozen ?: setOf(id)
                                    uploadExcluded = if (check) uploadExcluded - group else uploadExcluded + group
                                }, modifier = Modifier.semantics {
                                    contentDescription = "选中上传 " + word.wordText() + " " + id.take(8)
                                })
                                Text("#" + word.wordId() + " " + word.wordText() + (if (frozen != null) " · 续传 " + frozenBatch.take(6) else "") +
                                    " · " + id.take(8), modifier = Modifier.weight(1f))
                                TextButton(onClick = { playAttempt(attempt) }) { Text("回听") }
                            }
                        }
                    }
                }
            }, confirmButton = {
                TextButton(enabled = included.isNotEmpty(), onClick = {
                    stopPlayback()
                    uploadReview = false
                    busy = true
                    exchangeJob = scope.launch {
                        try { message = cloud.upload(store, included) { step -> withContext(Dispatchers.Main) { message = step } } }
                        catch (e: CancellationException) { message = "停止上传。已写分包保留，可重新核验后续传。"; throw e }
                        catch (e: Exception) { message = "上传失败：" + (e.message ?: "未知错误") + "；本机保留" }
                        finally { exchangeJob = null; busy = false }
                    }
                }) { Text("确认上传") }
            }, dismissButton = { TextButton(onClick = { uploadReview = false; stopPlayback() }) { Text("取消") } })
    }
}
