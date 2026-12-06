package com.kienhoang.dualsubreplay.listening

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
    return texts.toList()
}

@Composable
internal fun DictionaryOfflineDialog(goal: String, cards: List<DictionaryStudyCard>, snapshot: DictionarySnapshot, original: LtwfOriginal, onClose: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val voice = remember(context) { ListeningNaturalVoice(context) }
    val pages = remember(context) { OriginalLessonCache(context) }
    val scope = rememberCoroutineScope()
    var job by remember { mutableStateOf<Job?>(null) }
    var texts by remember(goal, cards, snapshot, original) { mutableStateOf<List<String>?>(null) }
    val groups = remember(goal, cards) {
        if (goal == LTWF_COURSE) cards.mapNotNull { ltwfGroupForRecord(it.id) }.distinct() else emptyList()
    }
    var ready by remember { mutableIntStateOf(0) }
    var failed by remember { mutableIntStateOf(0) }
    var failureDetail by remember { mutableStateOf("") }
    var bytes by remember { mutableLongStateOf(0L) }
    var pagesReady by remember { mutableIntStateOf(0) }
    var status by remember { mutableStateOf("Checking local files…") }
    suspend fun refresh(items: List<String>) {
        val result = withContext(Dispatchers.IO) {
            val files = items.mapNotNull(voice::cached)
            files.size to files.sumOf { it.length() }
        }
        ready = result.first
        bytes = result.second
    }
    LaunchedEffect(goal, cards, snapshot, original) {
        val items = withContext(Dispatchers.Default) { dictionaryOfflineAudio(goal, cards, snapshot, original) }
        texts = items
        refresh(items)
        status = "Ready to download missing audio."
    }
    Dialog(onDismissRequest = { job?.cancel(); onClose() }) {
        Surface(shape = MaterialTheme.shapes.large) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Offline learning resources", style = MaterialTheme.typography.titleLarge)
                Text(cards.size.toString() + " course records · " + (texts?.size ?: 0) + " unique audio clips")
                Text("Google audio: " + ready + "/" + (texts?.size ?: 0) +
                    " · " + String.format(Locale.ROOT, "%.1f MB", bytes / 1048576.0))
                val total = texts?.size ?: 0
                LinearProgressIndicator(progress = { if (total == 0) 0f else ready.toFloat() / total }, modifier = Modifier.fillMaxWidth())
                if (groups.isNotEmpty()) Text("Original page bundles verified this run: " + pagesReady + "/" + groups.size)
                if (failed > 0) Text("Failed this run: " + failed + " · retry missing files only", color = MaterialTheme.colorScheme.error)
                if (failureDetail.isNotBlank()) Text(failureDetail, color = MaterialTheme.colorScheme.error)
                Text(status)
                Text("Saved MP3s are permanent app data, not temporary cache. Reopening or updating Replay does not clear them. Uninstalling or clearing app data removes them.", style = MaterialTheme.typography.bodySmall)
                Button(enabled = texts != null && job == null, onClick = {
                    val items = texts.orEmpty()
                    job = scope.launch {
                        failed = 0
                        failureDetail = ""
                        pagesReady = 0
                        try {
                            var consecutive = 0
                            refresh(items)
                            for ((index, text) in items.withIndex()) {
                                ensureActive()
                                if (withContext(Dispatchers.IO) { voice.cached(text) } != null) continue
                                status = "Downloading Google audio " + (ready + 1) + "/" + items.size
                                var reason = ""
                                val file = voice.cachedOrDownloadWithReason(text) { reason = it }
                                if (file != null) {
                                    ready++; bytes += file.length(); consecutive = 0
                                } else {
                                    failed++; consecutive++
                                    // Keep the initiating reason if later clips only hit cooldown.
                                    if (failureDetail.isEmpty() || !reason.contains("暂时冷却"))
                                        failureDetail = "第 ${index + 1} 段：${reason.ifBlank { "未知下载错误" }}"
                                    if (consecutive >= 3 || reason.contains("HTTP 429") || reason.contains("本机可用空间不足")) {
                                        consecutive = 3
                                        break
                                    }
                                }
                                delay(350)
                            }
                            if (consecutive < 3) for (group in groups) {
                                ensureActive()
                                status = "Saving original lesson " + group
                                val ok = withContext(Dispatchers.IO) { runInterruptible { pages.downloadGroup(group) } }
                                if (ok) pagesReady++ else failed++
                            }
                            refresh(items)
                            status = if (ready == items.size && pagesReady == groups.size)
                                "All listed audio and static lesson bundles saved. Speech recognition and dynamic quiz behavior depend on the device."
                            else "Some resources are missing. Tap download again to resume."
                        } catch (cancelled: CancellationException) {
                            status = "Paused. Completed files are retained."
                            throw cancelled
                        } catch (_: Exception) {
                            status = "Download interrupted. Completed files are retained."
                        } finally { job = null }
                    }
                }, modifier = Modifier.fillMaxWidth()) { Text("Download / resume all missing") }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(enabled = job != null, onClick = { job?.cancel() }) { Text("Pause") }
                    TextButton(onClick = { job?.cancel(); onClose() }) { Text("Close") }
                }
            }
        }
    }
}
