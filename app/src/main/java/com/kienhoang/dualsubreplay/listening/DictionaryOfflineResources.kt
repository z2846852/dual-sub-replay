package com.kienhoang.dualsubreplay.listening

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.*
import com.kienhoang.dualsubreplay.translation.MAX_GOOGLE_SPEECH_CHARS
import java.util.Locale

/** LTWF marks example expressions with one, two or three square brackets. Keep the original text. */
internal fun ltwfStudyExamples(text: String): List<String> {
    val result = mutableListOf<String>()
    var start = -1
    var depth = 0
    text.forEachIndexed { index, c ->
        when (c) {
            '[' -> { if (depth == 0) start = index + 1; depth++ }
            ']' -> if (depth > 0) {
                depth--
                if (depth == 0 && start >= 0) {
                    val value = text.substring(start, index).replace('_', ' ').filterNot { it in "{}[]" }.trim()
                    if (value.isNotBlank()) result.add(value)
                }
            }
        }
    }
    return result.distinct()
}

/** Stable chunks shared by download and playback; never silently truncate a long definition. */
internal fun dictionaryAudioChunks(text: String): List<String> {
    var rest = text.trim()
    val result = mutableListOf<String>()
    while (rest.isNotEmpty()) {
        val limit = minOf(rest.length, MAX_GOOGLE_SPEECH_CHARS)
        var end = if (limit == rest.length) limit else rest.lastIndexOf(' ', limit).takeIf { it > 0 } ?: limit
        if (end < rest.length && end > 0 && rest[end - 1].isHighSurrogate() && rest[end].isLowSurrogate()) end--
        result.add(rest.substring(0, end).trim())
        rest = rest.substring(end).trimStart()
    }
    return result.filter { it.isNotBlank() }
}

/** All available senses/examples/phrases, plus the exact strings used by study playback. */
internal fun dictionaryOfflineAudio(goal: String, cards: List<DictionaryStudyCard>, snapshot: DictionarySnapshot, original: LtwfOriginal): List<String> {
    val texts = linkedSetOf<String>()
    fun add(text: String) {
        texts.addAll(dictionaryAudioChunks(text))
        // The study page also pronounces any individually tapped word in a definition or example.
        dictionaryWordRanges(text).forEach { range -> texts.add(text.substring(range)) }
    }
    cards.forEach { card ->
        add(card.word); add(card.meaning); card.examples.forEach(::add)
        if (isOriginalLtwfGoal(goal)) {
            original.records(goal).firstOrNull { "original:" + it.id == card.id }?.aliases?.forEach(::add)
        } else {
            snapshot.lookup(card.word).forEach { entry ->
                entry.forms.forEach(::add)
                entry.senses.forEach { sense ->
                    add(sense.definition); sense.examples.forEach(::add); sense.collocations.forEach(::add)
                }
            }
        }
    }
    if (goal == CORE_360_GOAL) core360Lines(snapshot).forEach { line ->
        add(line.word); add(line.meaning); line.sentence?.let(::add)
    }
    return texts.toList()
}

@Composable
internal fun DictionaryOfflineDialog(goal: String, cards: List<DictionaryStudyCard>, snapshot: DictionarySnapshot, original: LtwfOriginal, onClose: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val voice = remember(context) { ListeningNaturalVoice(context) }
    val task by OfflineAudioDownloadService.state.collectAsState()
    var request by remember(goal) { mutableStateOf<OfflineAudioBatch?>(null) }
    var ready by remember(goal) { mutableIntStateOf(0) }
    var bytes by remember(goal) { mutableLongStateOf(0L) }
    var status by remember(goal) { mutableStateOf("") }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        request?.let { status = OfflineAudioDownloadService.start(context, it).orEmpty() }
    }
    LaunchedEffect(goal, cards, snapshot, original, task.running) {
        val batch = withContext(Dispatchers.IO) {
            val groups = if (goal == LTWF_COURSE) cards.mapNotNull { ltwfGroupForRecord(it.id) }.distinct() else emptyList()
            OfflineAudioBatch(goal, dictionaryOfflineAudio(goal, cards, snapshot, original), groups)
        }
        request = batch
        if (!task.running || task.goal != goal) {
            val local = withContext(Dispatchers.IO) { batch.texts.mapNotNull(voice::cached) }
            ready = local.size
            bytes = local.sumOf { it.length() }
        }
    }
    Dialog(onDismissRequest = onClose) {
        Surface(shape = MaterialTheme.shapes.large) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val batch = request
                val current = task.takeIf { it.goal == goal }
                val total = current?.total ?: batch?.texts?.size ?: 0
                val done = current?.ready ?: ready
                val size = current?.bytes ?: bytes
                Text("离线学习资源", style = MaterialTheme.typography.titleLarge)
                Text("Google 音频：$done / $total · " + String.format(Locale.ROOT, "%.1f MB", size / 1048576.0))
                LinearProgressIndicator(progress = { if (total == 0) 0f else done.toFloat() / total }, modifier = Modifier.fillMaxWidth())
                if (batch?.groups?.isNotEmpty() == true) {
                    Text("本轮原版课件：${current?.pagesReady ?: 0} / ${batch.groups.size}")
                }
                current?.failure?.takeIf { it.isNotBlank() }?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Text(status.ifBlank {
                    when {
                        current != null -> current.status
                        task.running -> "另一个词包正在后台下载。"
                        batch == null -> "正在检查已有文件…"
                        else -> "关闭此窗不会暂停下载。"
                    }
                })
                Button(enabled = batch != null && !task.running && total > 0, onClick = {
                    status = ""
                    if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    else if (batch != null) status = OfflineAudioDownloadService.start(context, batch).orEmpty()
                }, modifier = Modifier.fillMaxWidth()) { Text("后台下载 / 续传") }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(enabled = current?.running == true, onClick = { OfflineAudioDownloadService.pause(context) }) { Text("暂停") }
                    TextButton(onClick = onClose) { Text("关闭") }
                }
            }
        }
    }
}
