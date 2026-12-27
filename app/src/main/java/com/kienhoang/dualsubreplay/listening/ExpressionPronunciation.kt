package com.kienhoang.dualsubreplay.listening

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaPlayer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

@Composable
private fun ExpressionResult(result: JSONObject?, compact: Boolean = false, expandable: Boolean = true) {
    if (result == null) return
    val scores = expressionSubscores(result)
    if (scores.length() > 0 && result.numericPronunciationScore() != null) {
        val labels = listOf("目标词" to "target_words", "可懂度" to "intelligibility", "流畅度" to "fluency")
        Text(labels.joinToString(" · ") { (label, key) ->
            label + " " + (if (scores.has(key)) scores.getInt(key).toString() else "—")
        }, style = MaterialTheme.typography.labelMedium)
    }
    val feedback = listOf(
        result.optString("heard_text").takeIf { it.isNotBlank() }?.let { "盲听：" + it }.orEmpty(),
        result.optString("evidence"), result.optString("note")
    ).filter { it.isNotBlank() }.joinToString("\n")
    PronunciationFeedback(feedback, compact = compact, expandable = expandable)
}

/**
 * The press-and-hold control must never be inside the scroll gesture area.
 * Everything that changes while the pointer is down uses a fixed-size slot.
 */
@Composable
internal fun ExpressionCaptureLayout(
    modifier: Modifier = Modifier,
    promptKey: Any? = null,
    details: @Composable ColumnScope.() -> Unit,
    controls: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        key(promptKey) {
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp), content = details)
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp), content = controls)
    }
}

@Composable
internal fun ExpressionRecordingMeter(recording: Boolean, levels: List<Float>, maxSeconds: Int = EXPRESSION_RECORD_SECONDS) {
    // Reserve the same space even while idle. Inserting/removing a waveform above the
    // held button was moving its hit bounds during an in-flight pointer gesture.
    val colors = MaterialTheme.colorScheme
    var elapsed by remember { mutableIntStateOf(0) }
    LaunchedEffect(recording) {
        elapsed = 0
        if (recording) {
            val started = android.os.SystemClock.elapsedRealtime()
            while (elapsed < maxSeconds) {
                delay(200)
                elapsed = ((android.os.SystemClock.elapsedRealtime() - started) / 1000).toInt()
                    .coerceAtMost(maxSeconds)
            }
        }
    }
    Row(Modifier.fillMaxWidth().height(28.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(if (recording) "录音 $elapsed/${maxSeconds}秒" else "限时 ${maxSeconds}秒",
            modifier = Modifier.width(95.dp), style = MaterialTheme.typography.labelSmall,
            color = if (recording) colors.primary else colors.onSurfaceVariant)
        Canvas(Modifier.weight(1f).fillMaxHeight().semantics { contentDescription = "实时录音音量" }) {
            val step = size.width / levels.size.coerceAtLeast(1)
            levels.forEachIndexed { i, level ->
                val height = ((if (recording) level else 0f) * size.height * .45f).coerceAtLeast(1f)
                val x = (i + .5f) * step
                drawLine(if (recording) colors.primary else colors.outlineVariant,
                    Offset(x, size.height / 2 - height), Offset(x, size.height / 2 + height),
                    strokeWidth = step * .5f, cap = StrokeCap.Round)
            }
        }
    }
}

@Composable
internal fun ExpressionPronunciationScreen(
    store: PronunciationStore, onOverview: (PronunciationPromptKey?) -> Unit, onClose: () -> Unit,
    requestedId: Int? = null, requestSerial: Int = 0,
    overviewContent: PronunciationOverviewContent? = null, session: PronunciationFocusSession? = null,
) {
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val cloud = remember(context) { PronunciationCloud(context) }
    val voice = remember(context) { ListeningNaturalVoice(context) }
    val prefs = remember(context) { context.getSharedPreferences("expression_pronunciation_v1_settings", Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()
    var root by remember(store) { mutableStateOf<JSONObject?>(null) }
    var selected by remember { mutableIntStateOf(requestedId ?: prefs.getInt("selected", 1)) }
    var appliedRequest by remember { mutableIntStateOf(-1) }
    var autoReference by remember { mutableStateOf(prefs.getBoolean("reference", false)) }
    val listenFirst = session?.listenFirst ?: autoReference
    val lexicon = rememberPracticeLexicon()
    var recording by remember { mutableStateOf(false) }
    var recordJob by remember { mutableStateOf<Job?>(null) }
    var stopToken by remember { mutableStateOf<AtomicBoolean?>(null) }
    var levels by remember { mutableStateOf(List(40) { 0f }) }
    var playing by remember { mutableStateOf(false) }
    var voiceJob by remember { mutableStateOf<Job?>(null) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var playbackMessage by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var exchangeJob by remember { mutableStateOf<Job?>(null) }
    var uploadReview by remember { mutableStateOf(false) }
    var excluded by remember { mutableStateOf<Set<String>>(emptySet()) }
    var history by remember { mutableStateOf(false) }
    var deleteDraft by remember { mutableStateOf<Pair<Int, String>?>(null) }

    LaunchedEffect(store) {
        store.changes.collect { root = withContext(Dispatchers.IO) { store.snapshot() } }
    }
    val view = root
    val prompts = remember(view) { view?.words().orEmpty().sortedBy { it.wordId() } }
    val current = prompts.firstOrNull { it.wordId() == selected } ?: prompts.firstOrNull()
    val uploaded = remember(view) {
        view?.batches().orEmpty().filter { it.optBoolean("uploaded") }.mapTo(HashSet()) { it.getString("batch_id") }
    }
    val allAttempts = remember(view) { view?.allAttempts().orEmpty() }
    val pending = remember(allAttempts, uploaded) {
        allAttempts.filter { (_, a) -> !a.withheld() && a.optString("batch_id") !in uploaded }
    }
    val awaiting = remember(allAttempts, uploaded) {
        allAttempts.count { (_, a) -> a.optString("batch_id") in uploaded && a.optJSONObject("result") == null }
    }

    fun stopPlayback() {
        voiceJob?.cancel()
        voiceJob = null
        val old = player
        player = null
        runCatching { old?.release() }
        playing = false
        playbackMessage = ""
    }

    fun abortCapture(reason: String = "已取消本次朗读，未保存。") {
        if (recording) message = reason
        stopToken?.set(true)
        recordJob?.cancel()
        stopPlayback()
    }

    DisposableEffect(lifecycle, store) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                abortCapture("应用离开前台，朗读已停止，未自动跳题。")
                exchangeJob?.cancel()
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            abortCapture("已离开练习页，朗读已停止。")
            exchangeJob?.cancel()
        }
    }

    fun runExchange(label: String, work: suspend () -> String) {
        if (busy || recording) return
        stopPlayback()
        busy = true
        message = label
        exchangeJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try { message = work() }
            catch (e: CancellationException) {
                message = "已停止任务；本地录音和已写分包保留，可重试。"
                throw e
            } catch (e: Exception) { message = "任务失败：" + (e.message ?: "未知错误") + "；本机保留" }
            finally { busy = false; exchangeJob = null }
        }
    }

    fun syncCatalog() = runExchange("正在同步句子 / 短语题库…") {
        val added = cloud.syncExpressionCatalog(store)
        val total = withContext(Dispatchers.IO) { store.snapshot().words().size }
        "题库共 " + total + " 条 · 新增 " + added + " 条"
    }

    // First visit automatically pulls the private catalog. Offline revisits use the cached catalog.
    LaunchedEffect(view != null) {
        if (view != null && prompts.isEmpty()) syncCatalog()
    }

    fun select(prompt: JSONObject) {
        if (busy || recording || current?.wordId() == prompt.wordId()) return
        stopPlayback()
        selected = prompt.wordId()
        prefs.edit().putInt("selected", selected).apply()
    }

    LaunchedEffect(view != null, requestedId, requestSerial) {
        if (view == null) return@LaunchedEffect
        requestedId?.let { id ->
            prompts.firstOrNull { it.wordId() == id }?.let {
                select(it)
                prefs.edit().putInt("selected", id).apply()
            }
        }
        appliedRequest = requestSerial
    }

    fun move(delta: Int) {
        val index = prompts.indexOfFirst { it.wordId() == current?.wordId() }
        val next = prompts.getOrNull(index + delta) ?: return
        select(next)
    }

    fun playFile(file: File, reference: JSONObject? = null) {
        if (!file.isFile) { stopPlayback(); playbackMessage = "本机音频不可用。"; return }
        fun fail() {
            stopPlayback()
            playbackMessage = "播放失败，可继续独立朗读。"
        }
        try {
            val media = MediaPlayer()
            player = media
            playing = true
            media.setDataSource(file.absolutePath)
            media.setOnPreparedListener { prepared ->
                if (player === prepared && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    runCatching { prepared.start() }.onSuccess {
                        playbackMessage = if (reference != null) "正在播放参考发音" else "正在回听原音"
                        if (reference != null) prefs.edit().putLong(
                            "reference_at_" + reference.expressionId(), System.currentTimeMillis()
                        ).apply()
                    }.onFailure { fail() }
                } else if (player === prepared) stopPlayback()
            }
            media.setOnCompletionListener { if (player === it) stopPlayback() }
            media.setOnErrorListener { failed, _, _ -> if (player === failed) fail(); true }
            media.prepareAsync()
        } catch (_: Exception) { fail() }
    }

    fun playReference(prompt: JSONObject) {
        if (busy || recording || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        stopPlayback()
        playing = true
        playbackMessage = "正在读取标准发音…"
        voiceJob = scope.launch {
            val file = try { withTimeoutOrNull(12_000L) { voice.cachedOrDownload(prompt.wordText()) } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
            currentCoroutineContext().ensureActive()
            voiceJob = null
            if (file == null) {
                playing = false
                playbackMessage = "参考音暂不可用，仍可盲读。"
            } else playFile(file, prompt)
        }
    }

    fun playAttempt(attempt: JSONObject) {
        if (recording || busy || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        stopPlayback()
        playFile(store.audioFile(attempt.getString("attempt_id")))
    }

    LaunchedEffect(current?.wordId(), listenFirst, requestedId, requestSerial, appliedRequest, overviewContent != null) {
        if (overviewContent == null && listenFirst && current != null && !busy && !recording &&
            (requestedId == null || appliedRequest == requestSerial)) playReference(current)
    }

    fun setAutoReference(enabled: Boolean) {
        autoReference = enabled
        prefs.edit().putBoolean("reference", enabled).apply()
        if (!enabled) stopPlayback()
    }

    fun openSessionItem(key: PronunciationPromptKey) {
        stopPlayback()
        session?.open(key)
    }

    fun returnToOverview() {
        if (busy || recording) return
        stopPlayback()
        onOverview(current?.let { PronunciationPromptKey(true, it.wordId()) })
    }

    fun startRecording(): AtomicBoolean? {
        val prompt = current ?: return null
        if (recording || busy || playing || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return null
        val token = AtomicBoolean(false)
        val id = prompt.wordId()
        val willReplace = prompt.attempts().any { it.isExpressionDraft() && !it.withheld() }
        val hadReference = heardRecentReference(System.currentTimeMillis(),
            prefs.getLong("reference_at_" + prompt.expressionId(), 0))
        stopPlayback()
        stopToken = token
        recording = true
        message = ""
        levels = List(40) { 0f }
        recordJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var saved = false
            try {
                val wav = recordPronunciation(token, EXPRESSION_RECORD_SECONDS) { level -> levels = levels.drop(1) + level }
                // Unlike a short isolated word, a sentence must not silently save a truncated take.
                require(wav.size < store.audioByteLimit) { "达到 20 秒上限，本次未保存，原录音保留。请缩短停顿并重录" }
                while (!token.get()) delay(20)
                currentCoroutineContext().ensureActive()
                if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@launch
                withContext(Dispatchers.IO) {
                    currentCoroutineContext().ensureActive()
                    store.addAttempt(id, "", hadReference, wav, false)
                }
                message = (if (willReplace) "已替换待上传录音 E" else "已保存 E") + prompt.wordId() +
                    if (hadReference) " · 跟读" else " · 盲读"
                saved = true
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { message = "未保存：" + (e.message ?: "录音失败") }
            finally { recording = false; stopToken = null; recordJob = null }
            if (saved && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                if (session != null) {
                    if (session.advanceAfterSave) {
                        val next = session.next
                        if (next != null) openSessionItem(next) else message += " · 本组已练到末题"
                    }
                    return@launch
                }
                val index = prompts.indexOfFirst { it.wordId() == id }
                val next = prompts.getOrNull(index + 1)
                if (next != null && index >= 0) {
                    select(next)
                } else message += " · 已到题库末尾"
            }
        }
        return token
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        message = if (granted) "麦克风已授权，请重新按住朗读。" else "未授权麦克风，请在系统权限中允许后重试。"
    }

    if (overviewContent != null) {
        overviewContent(listOf(
            PronunciationOverviewAction("表达默认示范", checked = autoReference,
                testTag = "pronunciation_manage_expression_reference") { setAutoReference(!autoReference) },
            PronunciationOverviewAction("下载新增表达") { syncCatalog() },
            PronunciationOverviewAction("上传录音 (${pending.size})", pending.isNotEmpty()) {
                stopPlayback(); excluded = emptySet(); uploadReview = true
            },
            PronunciationOverviewAction("拉取表达评分 · 本机待评 $awaiting", uploaded.isNotEmpty()) {
                runExchange("正在拉取表达评分…") { cloud.pull(store) }
            },
        ), busy || recording, playbackMessage.ifBlank { message }, exchangeJob?.let { job -> { job.cancel() } })
    } else Dialog(onDismissRequest = ::returnToOverview,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false, decorFitsSystemWindows = false)) {
        Scaffold(topBar = {
            PracticeTopBar(session?.positionLabel, !busy && !recording, ::returnToOverview,
                exchangeJob?.let { job -> { job.cancel() } })
        }) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).navigationBarsPadding().padding(horizontal = 16.dp)) {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (view == null || current == null) {
                    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        if (busy || view == null) CircularProgressIndicator()
                        else {
                            Text("尚未下载句子 / 短语题库")
                            Button(onClick = { syncCatalog() }, enabled = !busy) { Text("同步 English 题库") }
                        }
                    }
                } else {
                    val latest = current.latest()
                    val result = latest?.optJSONObject("result")
                    val recent = heardRecentReference(System.currentTimeMillis(), prefs.getLong("reference_at_" + current.expressionId(), 0))
                    val index = prompts.indexOfFirst { it.wordId() == current.wordId() }
                    Surface(Modifier.fillMaxSize().testTag("pronunciation_focus"), color = MaterialTheme.colorScheme.background) {
                            ExpressionCaptureLayout(Modifier.fillMaxSize().padding(vertical = 10.dp), promptKey = current.wordId(), details = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(PronunciationPromptKey(true, current.wordId()).label,
                                        modifier = Modifier.weight(1f).testTag("pronunciation_focus_number"), style = MaterialTheme.typography.labelLarge)
                                    PronunciationBadge(view.attemptStatus(latest), result?.numericPronunciationScore())
                                    TextButton(onClick = { history = true }, enabled = !busy && !recording && current.attempts().isNotEmpty()) {
                                        Text("历史 " + current.attempts().size)
                                    }
                                }
                                Text(current.wordText(), style = MaterialTheme.typography.headlineMedium, modifier = Modifier.testTag("pronunciation_focus_prompt"))
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    TextButton(enabled = !busy && !recording, onClick = {
                                        if (playing) stopPlayback() else playReference(current)
                                    }) { Text(if (playing) "停止播放" else "听示范") }
                                    if (latest != null) TextButton(enabled = !busy && !recording,
                                        onClick = { playAttempt(latest) }) { Text("回听原音") }
                                }
                                PracticeMeaning(current.wordText(), lexicon, !busy && !recording,
                                    supplied = (current.opt("text_zh") as? String)?.takeIf { it.isNotBlank() }
                                        ?: (current.opt("meaning_zh") as? String)?.takeIf { it.isNotBlank() })
                                Text(if (recent) "刚听过本题示范，本次录音算跟读" else "未听本题示范，本次录音算盲读",
                                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                if (latest?.isExpressionDraft() == true) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text("重录成功后替换这条待上传录音", modifier = Modifier.weight(1f),
                                            style = MaterialTheme.typography.labelSmall)
                                        TextButton(enabled = !busy && !recording, onClick = {
                                            stopPlayback()
                                            deleteDraft = current.wordId() to latest.getString("attempt_id")
                                        }) { Text("删除") }
                                    }
                                }
                                if (result != null) {
                                    HorizontalDivider()
                                    Text("上次录音的反馈", style = MaterialTheme.typography.titleSmall)
                                    ExpressionResult(result, compact = true, expandable = false)
                                }
                            }, controls = {
                                HoldPronunciationButton(
                                    enabled = !busy && !recording && !playing, recording = recording,
                                    label = when {
                                        recording -> "松开保存"
                                        latest?.isExpressionDraft() == true -> "按住重录 · 替换待传"
                                        latest != null -> "按住重读"
                                        else -> "按住朗读"
                                    },
                                    onStart = {
                                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                            startRecording()
                                        } else { permission.launch(Manifest.permission.RECORD_AUDIO); null }
                                    },
                                    onCancel = { token ->
                                        if (stopToken === token) abortCapture("触控已取消，录音未保存，请重新按住。")
                                    },
                                    modifier = Modifier.fillMaxWidth().height(52.dp).testTag("expression_record_hold"),
                                )
                                ExpressionRecordingMeter(recording, levels)
                                val ready = !busy && !recording
                                val hasUnrecorded = if (session != null) session.nextUnrecorded != null else
                                    prompts.any { it.wordId() != current.wordId() && it.attempts().isEmpty() }
                                PracticeStepBar(
                                    previous = if (ready && (session?.let { it.previous != null } ?: (index > 0))) ({
                                        if (session != null) session.previous?.let(::openSessionItem) else move(-1)
                                    }) else null,
                                    nextUnrecorded = if (ready && hasUnrecorded) ({
                                        if (session != null) session.nextUnrecorded?.let(::openSessionItem)
                                        else {
                                            val unrecorded = prompts.filter { it.attempts().isEmpty() }.mapTo(HashSet()) { it.wordId() }
                                            findPronunciationGridMove(prompts.map { it.wordId() }, current.wordId(), true,
                                                unrecorded::contains)?.let { item -> prompts.firstOrNull { it.wordId() == item.wordId }?.let(::select) }
                                        }
                                    }) else null,
                                    next = if (ready && (session?.let { it.next != null } ?: (index < prompts.lastIndex))) ({
                                        if (session != null) session.next?.let(::openSessionItem) else move(1)
                                    }) else null,
                                    nextPractice = if (ready && session != null) session.nextPractice?.let { item ->
                                        { openSessionItem(item) }
                                    } else null,
                                    cancel = if (recording) ({ abortCapture() }) else null,
                                )
                                PracticeNotice(playbackMessage.ifBlank { message })
                            })
                    }
                }
            }
        }
    }
    if (history && deleteDraft == null && current != null && view != null) AlertDialog(onDismissRequest = { history = false; stopPlayback() },
        title = { Text(PronunciationPromptKey(true, current.wordId()).label + " · 朗读历史") },
        text = {
            LazyColumn(Modifier.heightIn(max = 440.dp)) {
                items(current.attempts().asReversed(), key = { it.getString("attempt_id") }) { attempt ->
                    Column(Modifier.padding(vertical = 6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(attempt.optString("created_at").take(16).replace('T', ' '), modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.labelSmall)
                            PronunciationBadge(view.attemptStatus(attempt), attempt.optJSONObject("result")?.numericPronunciationScore())
                            TextButton(enabled = !busy, onClick = { playAttempt(attempt) }) { Text("回听") }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text((if (attempt.optBoolean("reference_played")) "跟读" else "盲读") +
                                if (attempt.optBoolean("superseded_draft")) " · 已替换，仅本机" else "",
                                modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
                            if (attempt.isExpressionDraft()) TextButton(enabled = !busy, onClick = {
                                stopPlayback()
                                deleteDraft = current.wordId() to attempt.getString("attempt_id")
                            }) { Text("删除") }
                        }
                        ExpressionResult(attempt.optJSONObject("result"))
                        HorizontalDivider()
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { history = false; stopPlayback() }) { Text("关闭") } })
    if (uploadReview && deleteDraft == null) {
        val included = pending.map { it.second.getString("attempt_id") }.filterNot { it in excluded }.toSet()
        val frozen = pending.filter { it.second.optString("batch_id").isNotBlank() }
            .groupBy { it.second.optString("batch_id") }
            .mapValues { (_, rows) -> rows.mapTo(HashSet()) { it.second.getString("attempt_id") } }
        AlertDialog(onDismissRequest = { uploadReview = false; stopPlayback() },
            title = { Text("上传 " + included.size + " 条原声到私有 English") },
            text = {
                Column {
                    Text("仅发送勾选的原录音、题目与练习记录到私有 English，Git 历史可能保留。已冻结的分包整批续传。")
                    LazyColumn(Modifier.heightIn(max = 340.dp)) {
                        items(pending, key = { it.second.getString("attempt_id") }) { (prompt, attempt) ->
                            val id = attempt.getString("attempt_id")
                            val group = frozen[attempt.optString("batch_id")] ?: setOf(id)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(id in included, onCheckedChange = { check ->
                                    excluded = if (check) excluded - group else excluded + group
                                })
                                Column(Modifier.weight(1f)) {
                                    Text(PronunciationPromptKey(true, prompt.wordId()).label + " · " + if (attempt.optBoolean("reference_played")) "跟读" else "盲读")
                                    Text(prompt.wordText(), style = MaterialTheme.typography.bodySmall)
                                }
                                Column {
                                    TextButton(onClick = { playAttempt(attempt) }) { Text("回听") }
                                    if (attempt.isExpressionDraft()) TextButton(onClick = {
                                        stopPlayback()
                                        deleteDraft = prompt.wordId() to id
                                    }) { Text("删除") }
                                    else Text("续传锁定", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = !busy && included.isNotEmpty(), onClick = {
                    if (!busy && included.isNotEmpty()) {
                        uploadReview = false
                        runExchange("正在校验并上传表达原声…") {
                            cloud.upload(store, included) { progress ->
                                withContext(Dispatchers.Main) { message = progress }
                            }
                        }
                    }
                }) { Text("确认上传") }
            }, dismissButton = { TextButton(onClick = { uploadReview = false; stopPlayback() }) { Text("取消") } })
    }
    deleteDraft?.let { (number, attemptId) ->
        AlertDialog(onDismissRequest = { deleteDraft = null },
            title = { Text("删除 E" + number + " 的本机录音？") },
            text = { Text("此录音尚未进入上传批次。删除后不会上传，也不能回听；其他已上传的评分和历史保留。") },
            confirmButton = {
                TextButton(enabled = !busy && !recording, onClick = {
                    deleteDraft = null
                    runExchange("正在删除本机草稿…") {
                        val removed = withContext(Dispatchers.IO) { store.deleteExpressionDraft(attemptId) }
                        if (removed) "已删除 E" + number + " 的草稿" else "已移除草稿；本机文件清理未完成"
                    }
                }) { Text("确认删除") }
            }, dismissButton = { TextButton(onClick = { deleteDraft = null }) { Text("取消") } })
    }
}
