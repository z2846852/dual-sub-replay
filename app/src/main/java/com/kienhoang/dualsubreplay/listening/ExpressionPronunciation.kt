package com.kienhoang.dualsubreplay.listening

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaPlayer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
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

/** An independent catalog and attempt store, sharing only the verified WAV transport. */
@Composable
internal fun ExpressionPronunciationDialog(onBackToWords: () -> Unit, onClose: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    var store by remember { mutableStateOf<PronunciationStore?>(null) }
    var failure by remember { mutableStateOf(false) }
    LaunchedEffect(context) {
        try { store = withContext(Dispatchers.IO) { PronunciationStore.openExpressions(context) } }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { failure = true }
    }
    val opened = store
    if (opened != null) ExpressionPronunciationScreen(opened, onBackToWords, onClose)
    else AlertDialog(onDismissRequest = onBackToWords,
        title = { Text(if (failure) "表达练习记录读取失败" else "正在读取表达练习") },
        text = { Text("原有单词、表达编号和录音不会重置。") },
        confirmButton = { TextButton(onClick = onBackToWords) { Text("返回单词") } })
}

@Composable
private fun ExpressionResult(result: JSONObject?, compact: Boolean = false) {
    if (result == null) return
    val scores = result.optJSONObject("subscores")
    if (scores != null && result.numericPronunciationScore() != null) {
        val labels = listOf("目标词" to "target_words", "可懂度" to "intelligibility", "流畅度" to "fluency")
        Text(labels.joinToString(" · ") { (label, key) ->
            label + " " + (if (scores.has(key)) scores.getInt(key).toString() else "—")
        }, style = MaterialTheme.typography.labelMedium)
    }
    val feedback = listOf(
        result.optString("heard_text").takeIf { it.isNotBlank() }?.let { "盲听：" + it }.orEmpty(),
        result.optString("evidence"), result.optString("note")
    ).filter { it.isNotBlank() }.joinToString("\n")
    PronunciationFeedback(feedback, compact = compact)
}

@Composable
private fun ExpressionPronunciationScreen(store: PronunciationStore, onBackToWords: () -> Unit, onClose: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val cloud = remember(context) { PronunciationCloud(context) }
    val voice = remember(context) { ListeningNaturalVoice(context) }
    val prefs = remember(context) { context.getSharedPreferences("expression_pronunciation_v1_settings", Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()
    val gridState = rememberLazyGridState()
    var root by remember(store) { mutableStateOf<JSONObject?>(null) }
    var selected by remember { mutableIntStateOf(prefs.getInt("selected", 1)) }
    var autoReference by remember { mutableStateOf(prefs.getBoolean("reference", false)) }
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
    val recordedCount = prompts.count { it.attempts().isNotEmpty() }

    fun stopPlayback() {
        voiceJob?.cancel()
        voiceJob = null
        val old = player
        player = null
        runCatching { old?.release() }
        playing = false
        playbackMessage = ""
    }

    fun abortCapture() {
        if (recording) message = "朗读已中断，未自动跳题。"
        stopToken?.set(true)
        recordJob?.cancel()
        stopPlayback()
    }

    DisposableEffect(lifecycle, store) {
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

    fun move(delta: Int) {
        val index = prompts.indexOfFirst { it.wordId() == current?.wordId() }
        val next = prompts.getOrNull(index + delta) ?: return
        select(next)
        scope.launch { gridState.scrollToItem(index + delta) }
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

    LaunchedEffect(current?.wordId(), autoReference) {
        if (autoReference && current != null && !busy && !recording) playReference(current)
    }

    fun setAutoReference(enabled: Boolean) {
        autoReference = enabled
        prefs.edit().putBoolean("reference", enabled).apply()
        if (!enabled) stopPlayback()
    }

    fun startRecording(): AtomicBoolean? {
        val prompt = current ?: return null
        if (recording || busy || playing || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return null
        val token = AtomicBoolean(false)
        val id = prompt.wordId()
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
                require(wav.size < store.audioByteLimit) { "达到 20 秒上限，请缩短停顿并重录" }
                while (!token.get()) delay(20)
                currentCoroutineContext().ensureActive()
                if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@launch
                withContext(Dispatchers.IO) {
                    currentCoroutineContext().ensureActive()
                    store.addAttempt(id, "", hadReference, wav, false)
                }
                message = "已保存 " + prompt.expressionId() + if (hadReference) " · 跟读" else " · 盲读"
                saved = true
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { message = "未保存：" + (e.message ?: "录音失败") }
            finally { recording = false; stopToken = null; recordJob = null }
            if (saved && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                val index = prompts.indexOfFirst { it.wordId() == id }
                val next = prompts.getOrNull(index + 1)
                if (next != null && index >= 0) {
                    select(next)
                    gridState.scrollToItem(index + 1)
                } else message += " · 已到题库末尾"
            }
        }
        return token
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        message = if (granted) "麦克风已授权，请重新按住朗读。" else "未授权麦克风，请在系统权限中允许后重试。"
    }

    Dialog(onDismissRequest = { if (!busy && !recording) onClose() },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false, decorFitsSystemWindows = false)) {
        Scaffold(topBar = {
            Column(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("发音消消乐", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    TextButton(enabled = !busy && !recording, onClick = { syncCatalog() }) { Text("同步题库") }
                    TextButton(enabled = !recording && (!busy || exchangeJob != null),
                        onClick = { if (busy) exchangeJob?.cancel() else onClose() }) { Text(if (busy) "停止" else "返回") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    FilterChip(selected = false, enabled = !busy && !recording, onClick = {
                        stopPlayback(); onBackToWords()
                    }, label = { Text("单词") })
                    FilterChip(selected = true, onClick = {}, label = { Text("句子 / 短语") })
                    Spacer(Modifier.weight(1f))
                    Text("已录 " + recordedCount + "/" + prompts.size, style = MaterialTheme.typography.labelMedium)
                }
            }
        }, bottomBar = {
            Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 4.dp)) {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                Text("待传 " + pending.size + " · 待分析 " + awaiting, style = MaterialTheme.typography.labelMedium)
                if (message.isNotBlank()) Text(message, modifier = Modifier.heightIn(max = 72.dp).verticalScroll(rememberScrollState()),
                    style = MaterialTheme.typography.bodySmall)
                if (playbackMessage.isNotBlank()) Text(playbackMessage, style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        stopPlayback()
                        excluded = emptySet()
                        uploadReview = true
                    }, enabled = !busy && !recording && pending.isNotEmpty(), modifier = Modifier.weight(1f)) { Text("上传") }
                    OutlinedButton(onClick = { runExchange("正在同步表达分析…") { cloud.pull(store) } },
                        enabled = !busy && !recording && uploaded.isNotEmpty(), modifier = Modifier.weight(1f)) { Text("同步分析") }
                }
            }
        }) { padding ->
            BoxWithConstraints(Modifier.fillMaxSize().padding(padding).padding(horizontal = 12.dp)) {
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
                    val cardLimit = (maxHeight - 104.dp).coerceAtLeast(maxHeight * .62f)
                    val latest = current.latest()
                    val result = latest?.optJSONObject("result")
                    val recent = heardRecentReference(System.currentTimeMillis(), prefs.getLong("reference_at_" + current.expressionId(), 0))
                    val index = prompts.indexOfFirst { it.wordId() == current.wordId() }
                    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Surface(Modifier.fillMaxWidth().heightIn(max = cardLimit),
                            shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                            Column(Modifier.verticalScroll(rememberScrollState()).padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(current.expressionId() + if (current.expressionType() == "phrase") " · 短语" else " · 句子",
                                        modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                                    PronunciationBadge(view.attemptStatus(latest), result?.numericPronunciationScore())
                                    TextButton(onClick = { history = true }, enabled = !busy && !recording && latest != null) {
                                        Text("历史 " + current.attempts().size)
                                    }
                                }
                                Text(current.wordText(), style = MaterialTheme.typography.headlineSmall)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    FilterChip(selected = autoReference, enabled = !busy && !recording,
                                        onClick = { setAutoReference(!autoReference) },
                                        label = { Text(if (autoReference) "自动朗读：开" else "自动朗读：关") })
                                    TextButton(enabled = !busy && !recording, onClick = {
                                        if (playing) stopPlayback() else playReference(current)
                                    }) { Text(if (playing) "停止播放" else "示范") }
                                    if (latest != null) TextButton(enabled = !busy && !recording, onClick = {
                                        playAttempt(latest)
                                    }) { Text("回听") }
                                }
                                Text(if (recent) "听过本题示范 · 本次按跟读记录" else "未听本题示范 · 本次按盲读记录",
                                    style = MaterialTheme.typography.labelSmall)
                                if (recording) PronunciationInput("", {}, false, true, levels)
                                HoldPronunciationButton(
                                    enabled = !busy && !recording && !playing, recording = recording,
                                    label = if (recording) "松开保存" else if (latest != null) "按住重读" else "按住朗读",
                                    onStart = {
                                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                            startRecording()
                                        } else { permission.launch(Manifest.permission.RECORD_AUDIO); null }
                                    },
                                    onCancel = { token -> if (stopToken === token) abortCapture() },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    OutlinedButton(enabled = !busy && !recording && index > 0, modifier = Modifier.weight(1f),
                                        onClick = { move(-1) }) { Text("上一条") }
                                    OutlinedButton(enabled = !busy && (recording || index < prompts.lastIndex), modifier = Modifier.weight(1f),
                                        onClick = { if (recording) abortCapture() else move(1) }) { Text(if (recording) "取消" else "下一条") }
                                }
                                if (latest != null) {
                                    Text(if (latest.optBoolean("reference_played")) "上次录音 · 跟读" else "上次录音 · 盲读",
                                        style = MaterialTheme.typography.labelSmall)
                                    ExpressionResult(result, compact = true)
                                }
                            }
                        }
                        LazyVerticalGrid(columns = GridCells.Adaptive(minSize = 82.dp), state = gridState,
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(prompts, key = { it.wordId() }) { prompt ->
                                val latestAttempt = prompt.latest()
                                val isSelected = current.wordId() == prompt.wordId()
                                Surface(shape = RoundedCornerShape(10.dp),
                                    color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                                    modifier = Modifier.clickable(enabled = !busy && !recording, role = Role.Button) { select(prompt) }) {
                                    Column(Modifier.heightIn(min = 64.dp).padding(4.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                                        Text(prompt.expressionId(), style = MaterialTheme.typography.labelSmall, maxLines = 1)
                                        PronunciationBadge(view.attemptStatus(latestAttempt), latestAttempt?.optJSONObject("result")?.numericPronunciationScore())
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (history && current != null && view != null) AlertDialog(onDismissRequest = { history = false; stopPlayback() },
        title = { Text(current.expressionId() + " · 朗读历史") },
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
                        Text(if (attempt.optBoolean("reference_played")) "跟读" else "盲读", style = MaterialTheme.typography.labelMedium)
                        ExpressionResult(attempt.optJSONObject("result"))
                        HorizontalDivider()
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { history = false; stopPlayback() }) { Text("关闭") } })
    if (uploadReview) {
        val included = pending.map { it.second.getString("attempt_id") }.filterNot { it in excluded }.toSet()
        val frozen = pending.filter { it.second.optString("batch_id").isNotBlank() }
            .groupBy { it.second.optString("batch_id") }
            .mapValues { (_, rows) -> rows.mapTo(HashSet()) { it.second.getString("attempt_id") } }
        AlertDialog(onDismissRequest = { uploadReview = false; stopPlayback() },
            title = { Text("上传 " + included.size + " 条原声到私有 English") },
            text = {
                Column {
                    Text("仅发送勾选的原录音及题目编号，Git 历史可能保留。已冻结的分包整批续传。")
                    LazyColumn(Modifier.heightIn(max = 340.dp)) {
                        items(pending, key = { it.second.getString("attempt_id") }) { (prompt, attempt) ->
                            val id = attempt.getString("attempt_id")
                            val group = frozen[attempt.optString("batch_id")] ?: setOf(id)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(id in included, onCheckedChange = { check ->
                                    excluded = if (check) excluded - group else excluded + group
                                })
                                Column(Modifier.weight(1f)) {
                                    Text(prompt.expressionId() + " · " + if (attempt.optBoolean("reference_played")) "跟读" else "盲读")
                                    Text(prompt.wordText(), style = MaterialTheme.typography.bodySmall)
                                }
                                TextButton(onClick = { playAttempt(attempt) }) { Text("回听") }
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
}
