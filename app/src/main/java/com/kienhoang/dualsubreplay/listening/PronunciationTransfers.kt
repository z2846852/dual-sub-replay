package com.kienhoang.dualsubreplay.listening

import android.media.MediaPlayer
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.*
import org.json.JSONObject

internal data class ReviewTake(
    val key: PronunciationPromptKey, val text: String, val id: String, val batch: String,
    val created: String, val shadow: Boolean, val transcript: String, val retest: Boolean, val plan: String = "",
) {
    val token get() = "${key.expression}:$id"
    val group get() = if (batch.isBlank()) token else "${key.expression}:batch:$batch"
}

internal data class TransferInventory(
    val takes: List<ReviewTake> = emptyList(), val hasUploads: Boolean = false, val awaiting: Int = 0,
)

internal fun JSONObject.transferInventory(expression: Boolean): TransferInventory {
    val sent = batches().filter { it.optBoolean("uploaded") }.mapTo(hashSetOf()) { it.getString("batch_id") }
    var awaiting = 0
    val takes = allAttempts().mapNotNull { (entry, a) ->
        if (a.withheld()) return@mapNotNull null
        val batch = a.optString("batch_id")
        if (batch in sent) {
            if (a.optJSONObject("result") == null) awaiting++
            return@mapNotNull null
        }
        ReviewTake(PronunciationPromptKey(expression, entry.wordId()), entry.wordText(),
            a.getString("attempt_id"), batch, a.optString("created_at"), a.optBoolean("reference_played"),
            a.optString("transcript"), a.optBoolean("retest"), a.optString("practice_mode"))
    }
    return TransferInventory(takes, sent.isNotEmpty(), awaiting)
}

internal fun List<ReviewTake>.consentedIds(expression: Boolean): Set<String> =
    filter { it.key.expression == expression }.mapTo(linkedSetOf()) { it.id }

// Input is newest first. A frozen group that includes a latest take must stay intact.
internal fun List<ReviewTake>.excludeOlderGroups(): Set<String> {
    val latest = distinctBy { it.key to it.retest }
    return map { it.group }.toSet() - latest.map { it.group }.toSet()
}

internal class PracticeTransfers(private val cloud: PronunciationCloud, private val scope: CoroutineScope) {
    private var job by mutableStateOf<Job?>(null)
    val running get() = job != null
    var progress by mutableStateOf("")
        private set
    var report by mutableStateOf("")
        private set
    fun cancel() { job?.cancel() }
    fun dismissReport() { report = "" }

    // One consent snapshot, two independent stores. A failed bank never requeues the successful one.
    fun run(stores: List<PronunciationStore>, selection: List<ReviewTake>? = null, catalog: Boolean = false) {
        if (running || stores.isEmpty()) return
        report = ""
        job = scope.launch(start = CoroutineStart.LAZY) {
            val results = mutableListOf<String>()
            try {
                for (store in stores) {
                    ensureActive()
                    val prefix = if (store.expressionMode) "短句 / 短语" else "单词"
                    val ids = selection?.consentedIds(store.expressionMode)
                    if (ids != null && ids.isEmpty()) continue
                    progress = when {
                        catalog -> "正在下载句子和短语…"
                        ids == null -> "正在拉取$prefix 评分…"
                        else -> "正在核验$prefix 录音…"
                    }
                    val result = try {
                        when {
                            catalog -> "新增 ${cloud.syncExpressionCatalog(store)} 条"
                            ids == null -> cloud.pull(store)
                            else -> cloud.upload(store, ids) { step ->
                                withContext(Dispatchers.Main) { progress = "$prefix · $step" }
                            }
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { "未完成，保留本机记录。\n" + (e.message ?: "请重试") }
                    results.add("$prefix\n$result")
                }
            } catch (e: CancellationException) {
                results.add("操作已停止。已写入的分包保留，下次上传会核验并续传。")
                throw e
            } finally {
                report = results.joinToString("\n\n")
                progress = ""
                job = null
            }
        }
        job?.start()
    }
}

@Composable
internal fun rememberPracticeTransfers(): PracticeTransfers {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val transfers = remember(context, scope) { PracticeTransfers(PronunciationCloud(context), scope) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, transfers) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) transfers.cancel() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); transfers.cancel() }
    }
    return transfers
}

@Composable
internal fun RecordingReview(
    takes: List<ReviewTake>, stores: List<PronunciationStore>,
    onDismiss: () -> Unit, onUpload: (List<ReviewTake>) -> Unit,
) {
    var excluded by remember { mutableStateOf(emptySet<String>()) }
    val selected = remember(takes, excluded) { takes.filterNot { it.group in excluded } }
    val words = selected.count { !it.key.expression }
    var playing by remember { mutableStateOf<String?>(null) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var failure by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf<ReviewTake?>(null) }
    var removing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    fun stop() {
        val old = player
        player = null
        playing = null
        old?.release()
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) stop() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); stop() }
    }
    fun play(take: ReviewTake) {
        val wasPlaying = playing == take.token
        stop()
        failure = ""
        if (wasPlaying) return
        try {
            val store = stores.first { it.expressionMode == take.key.expression }
            val media = MediaPlayer()
            player = media
            playing = take.token
            media.setDataSource(store.audioFile(take.id).absolutePath)
            media.setOnCompletionListener { if (player === it) stop() }
            media.setOnErrorListener { mp, _, _ ->
                if (player === mp) { stop(); failure = "无法回听 ${take.key.label}" }
                true
            }
            media.setOnPreparedListener { if (player === it) it.start() }
            media.prepareAsync()
        } catch (_: Exception) { stop(); failure = "无法回听 ${take.key.label}" }
    }
    Dialog(onDismissRequest = { if (!removing) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 14.dp)) {
                Text("上传到私有 English", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 8.dp))
                Text("单词 $words · 短句 / 短语 ${selected.size - words} · 共选 ${selected.size}/${takes.size}")
                Text("含原声、题目、示范播放情况和可选转写，Git 历史可能保留。取消勾选只影响本次，续传按整批选择。",
                    style = MaterialTheme.typography.bodySmall)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = { excluded = emptySet() }) { Text("全选") }
                    TextButton(onClick = { excluded = takes.mapTo(hashSetOf()) { it.group } }) { Text("全不选") }
                    TextButton(onClick = {
                        excluded = takes.excludeOlderGroups()
                    }) { Text("每题最新") }
                }
                if (failure.isNotEmpty()) Text(failure, color = MaterialTheme.colorScheme.error)
                LazyColumn(Modifier.weight(1f).testTag("pronunciation_review_list")) {
                    items(takes, key = { it.token }) { take ->
                        val checked = take.group !in excluded
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Row(Modifier.weight(1f).toggleable(checked, role = Role.Checkbox) {
                                excluded = if (it) excluded - take.group else excluded + take.group
                            }.heightIn(min = 54.dp), verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked, onCheckedChange = null)
                                Column(Modifier.padding(8.dp)) {
                                    Text("${take.key.label}  ${take.text}", style = MaterialTheme.typography.bodyMedium)
                                    Text(listOfNotNull(if (take.shadow) "跟读" else "朗读",
                                        "跟读未播放".takeIf { take.plan == "shadow" && !take.shadow },
                                        "复测".takeIf { take.retest }, take.id.take(6),
                                        "整批续传 ${take.batch.take(6)}".takeIf { take.batch.isNotBlank() }
                                    ).joinToString(" · "), style = MaterialTheme.typography.labelSmall)
                                    if (take.transcript.isNotBlank()) Text(take.transcript, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            TextButton(onClick = { play(take) }) { Text(if (playing == take.token) "停止" else "回听") }
                            if (take.key.expression && take.batch.isBlank()) TextButton(onClick = {
                                stop(); deleting = take
                            }) { Text("删除") }
                        }
                        HorizontalDivider()
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(enabled = !removing, onClick = onDismiss) { Text("取消") }
                    Button(enabled = !removing && selected.isNotEmpty(), onClick = { stop(); onUpload(selected) },
                        modifier = Modifier.testTag("pronunciation_review_confirm")) { Text("确认上传 ${selected.size} 条") }
                }
            }
        }
    }
    deleting?.let { take ->
        AlertDialog(onDismissRequest = { if (!removing) deleting = null },
            title = { Text("删除 ${take.key.label} 的本机草稿？") },
            text = { Text("这条原声将无法回听，已上传录音和评分不受影响。") },
            confirmButton = {
                TextButton(enabled = !removing, onClick = {
                    removing = true
                    scope.launch {
                        try {
                            val removed = withContext(Dispatchers.IO) { stores.first { it.expressionMode }.deleteExpressionDraft(take.id) }
                            excluded = excluded + take.group
                            if (!removed) failure = "已移除草稿，本机文件清理未完成"
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { failure = "未能删除草稿，请重试" }
                        finally { removing = false; deleting = null }
                    }
                }) { Text("确认删除") }
            }, dismissButton = { TextButton(enabled = !removing, onClick = { deleting = null }) { Text("取消") } })
    }
}
