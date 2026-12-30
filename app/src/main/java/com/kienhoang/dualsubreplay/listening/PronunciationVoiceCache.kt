package com.kienhoang.dualsubreplay.listening

import android.content.Context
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

internal data class VoiceInventory(
    val words: Set<String> = emptySet(), val phrases: Set<String> = emptySet(),
    val ready: Set<String> = emptySet(), val failed: Int = 0,
    val running: Boolean = false, val scanning: Boolean = false, val message: String = "",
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

/** All local practice prompts use the same exact text keys as live playback. No recordings,
 * transcriptions, results or notes are sent to the speech service. Opening a page only scans disk. */
internal object PronunciationVoiceCache {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val progress = MutableStateFlow(VoiceInventory())
    val state = progress.asStateFlow()
    private var job: Job? = null

    fun available(text: String) = progress.update { s ->
        when {
            text !in s.all || text in s.ready -> s
            s.missing == 1 -> s.copy(ready = s.ready + text, failed = 0, message = "")
            else -> s.copy(ready = s.ready + text)
        }
    }

    @Synchronized fun pause() { if (progress.value.running) job?.cancel() }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Synchronized fun refresh(context: Context, fetch: Boolean) {
        if (job?.isCompleted == false) return
        val app = context.applicationContext
        progress.update { it.copy(running = fetch, scanning = true, message = if (fetch) "" else it.message) }
        job = scope.launch(start = CoroutineStart.ATOMIC) {
            try {
                val voice = ListeningNaturalVoice(app)
                fun texts(store: PronunciationStore) = store.snapshot().words().map { it.wordText() }
                    .filter { it.isNotBlank() }.toCollection(linkedSetOf())
                val words = texts(PronunciationStore.open(app))
                val phrases = texts(PronunciationStore.openExpressions(app))
                val ready = (words + phrases).filterTo(hashSetOf()) { ensureActive(); voice.cached(it) != null }
                progress.update { previous ->
                    VoiceInventory(words, phrases, ready, running = fetch,
                        failed = if (fetch || ready.size == (words + phrases).size) 0 else previous.failed,
                        message = if (fetch || ready.size == (words + phrases).size) "" else previous.message)
                }
                if (!fetch) return@launch
                var streak = 0
                var attempted = false
                for (text in progress.value.queue()) {
                    ensureActive()
                    if (voice.cached(text) != null) { available(text); continue }
                    if (text.length > MAX_GOOGLE_SPEECH_CHARS) {
                        progress.update { it.copy(failed = it.failed + 1, message = "有题目超出 Google 长度限制") }
                        continue
                    }
                    if (attempted) delay(2_000)
                    attempted = true
                    var reason = ""
                    val file = voice.cachedOrDownloadWithReason(text) { reason = it }
                    ensureActive()
                    if (file != null) {
                        available(text)
                        streak = 0
                    } else {
                        streak++
                        progress.update { it.copy(failed = it.failed + 1,
                            message = reason.ifBlank { "Google 语音暂不可用" }) }
                        if (streak >= 2) break
                    }
                }
            } catch (e: CancellationException) {
                progress.update { it.copy(message = "已暂停，保留已缓存语音") }
                throw e
            } catch (_: Exception) {
                progress.update { it.copy(message = "读取或缓存失败，点刷新重试") }
            } finally {
                progress.update { it.copy(scanning = false, running = false) }
            }
        }
    }
}

@Composable
internal fun PracticeVoiceCacheBar(compact: Boolean = false, refreshKey: Int = 0) {
    val context = LocalContext.current.applicationContext
    val s by PronunciationVoiceCache.state.collectAsState()
    LaunchedEffect(context, refreshKey) { PronunciationVoiceCache.refresh(context, false) }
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
            TextButton(enabled = !s.scanning, onClick = {
                if (s.running) PronunciationVoiceCache.pause() else PronunciationVoiceCache.refresh(context, true)
            }, modifier = Modifier.testTag("pronunciation_cache_refresh")) {
                Text(when {
                    s.running -> "暂停"
                    s.failed > 0 -> "重试缺失"
                    s.message.startsWith("已暂停") -> "继续缓存"
                    total > 0 && s.missing == 0 -> "刷新"
                    else -> "刷新并缓存"
                })
            }
        }
        if (s.scanning) LinearProgressIndicator(Modifier.fillMaxWidth())
        else LinearProgressIndicator(progress = { s.fraction }, modifier = Modifier.fillMaxWidth())
        if (s.message.isNotBlank()) Text(s.message, style = MaterialTheme.typography.labelSmall)
        else if (!compact && !s.running && s.missing > 0)
            Text("仅向 Google 发送缺少示范音的题目文字", style = MaterialTheme.typography.labelSmall)
    }
}
