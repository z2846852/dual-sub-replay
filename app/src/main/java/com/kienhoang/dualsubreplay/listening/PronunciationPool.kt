package com.kienhoang.dualsubreplay.listening

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.AtomicFile
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.sqrt

private const val POOL_SIZE = 360
private const val SAMPLE_RATE = 16000
private const val CHUNK_SIZE = 20
private const val REMOTE_ROOT = "data/pronunciation"
private fun JSONArray.rows(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }
private fun JSONArray.strings(): List<String> = (0 until length()).map { getString(it) }
private fun JSONObject.words() = getJSONArray("words").rows()
private fun JSONObject.attempts() = getJSONArray("attempts").rows()
private fun JSONObject.latest() = attempts().lastOrNull()
private fun JSONObject.outcome() = latest()?.optJSONObject("result")?.optString("status").orEmpty()
private fun JSONObject.activeWords() = words().filter { it.outcome() != "green" }
private fun JSONObject.completedWords() = words().filter { it.outcome() == "green" }
private fun JSONObject.wordId() = getInt("word_id")
private fun JSONObject.wordText() = getString("word")
private fun JSONObject.batches() = getJSONArray("batches").rows()
private fun JSONObject.allAttempts() = words().flatMap { word ->
    word.attempts().map { attempt -> word to attempt }
}
private fun JSONObject.displayStatus(word: JSONObject): String {
    val attempt = word.latest() ?: return "new"
    val result = attempt.optJSONObject("result")?.optString("status").orEmpty()
    if (result.isNotBlank()) return result
    val batch = attempt.optString("batch_id")
    return if (batch.isNotBlank() && batches().any { it.optString("batch_id") == batch && it.optBoolean("uploaded") })
        "pending" else "recorded"
}

/** Separate from the existing vocabulary scores; all attempt IDs and word IDs are immutable. */
private class PronunciationStore(context: Context) {
    private val dir = File(context.noBackupFilesDir, "pronunciation-v1").apply { mkdirs() }
    private val stateFile = AtomicFile(File(dir, "state.json"))
    private var state = if (stateFile.baseFile.exists() || File(dir, "state.json.bak").exists()) {
        JSONObject(stateFile.openRead().bufferedReader(Charsets.UTF_8).use { it.readText() }).also {
            require(it.getInt("schema_version") == 1) { "不支持的发音记录版本" }
            it.words(); it.batches(); it.getJSONArray("candidates")
        }
    } else {
        val seed = (listOf("driver", "Java") + core360Roster()).distinctBy { it.lowercase(Locale.ROOT) }
        JSONObject().put("schema_version", 1).put("next_word_id", 1)
            .put("words", JSONArray()).put("batches", JSONArray()).put("candidates", JSONArray(seed))
            .also { refill(it); save(it) }
    }

    @Synchronized fun snapshot() = JSONObject(state.toString())

    fun audioFile(attemptId: String): File {
        require(runCatching { UUID.fromString(attemptId).toString() == attemptId }.getOrDefault(false))
        return File(dir, attemptId + ".wav")
    }

    private fun save(next: JSONObject) {
        val stream = stateFile.startWrite()
        try {
            stream.write(next.toString().toByteArray(Charsets.UTF_8))
            stateFile.finishWrite(stream)
        } catch (e: Exception) {
            stateFile.failWrite(stream)
            throw e
        }
    }

    @Synchronized private fun change(block: (JSONObject) -> Unit) {
        val next = JSONObject(state.toString())
        block(next)
        save(next)
        state = next
    }

    @Synchronized fun addAttempt(id: Int, transcript: String, referencePlayed: Boolean, wav: ByteArray) {
        require(wav.size > 44) { "没有有效录音" }
        val word = state.activeWords().firstOrNull { it.wordId() == id } ?: error("此词不在训练池")
        val attemptId = UUID.randomUUID().toString()
        val audio = audioFile(attemptId)
        audio.writeBytes(wav)
        try {
            change { root ->
                root.words().first { it.wordId() == word.wordId() }.getJSONArray("attempts")
                    .put(JSONObject().put("attempt_id", attemptId)
                        .put("transcript", transcript.trim().take(500))
                        .put("reference_played", referencePlayed)
                        .put("created_at", Instant.now().toString()))
            }
        } catch (e: Exception) {
            // Never delete an older recording. This file has not been associated with any state.
            audio.delete()
            throw e
        }
    }

    /** Reuse the same unfinished batch on retry, including if the server accepted the last PUT. */
    @Synchronized fun prepareBatch(): String? {
        state.batches().firstOrNull { !it.optBoolean("uploaded") }?.let { return it.getString("batch_id") }
        val unassigned = state.allAttempts().filter { (_, a) -> a.optString("batch_id").isBlank() }
        if (unassigned.isEmpty()) return null
        val id = UUID.randomUUID().toString()
        change { root ->
            root.allAttempts().filter { (_, a) -> a.optString("batch_id").isBlank() }
                .forEach { (_, a) -> a.put("batch_id", id) }
            root.getJSONArray("batches").put(JSONObject().put("batch_id", id).put("uploaded", false))
        }
        return id
    }

    @Synchronized fun markUploaded(id: String) = change { root ->
        root.batches().first { it.getString("batch_id") == id }.put("uploaded", true)
    }

    @Synchronized fun importResult(batchId: String, incoming: JSONObject, fallbackWords: List<String>): Int {
        require(incoming.getInt("schema_version") == 1 && incoming.getString("batch_id") == batchId)
        val rows = incoming.getJSONArray("items").rows()
        require(rows.size <= 5000)
        var added = 0
        change { root ->
            val batch = root.batches().first { it.getString("batch_id") == batchId && it.optBoolean("uploaded") }
            val known = root.allAttempts().filter { (_, a) -> a.optString("batch_id") == batchId }
                .associateBy { (_, a) -> a.getString("attempt_id") }
            val seen = HashSet<String>()
            for (item in rows) {
                val id = item.getString("attempt_id")
                require(seen.add(id)) { "分析包含重复的尝试 ID" }
                val (word, attempt) = known[id] ?: error("分析包含未知的尝试 ID")
                require(word.wordId() == item.getInt("word_id") && word.wordText() == item.getString("word")) { "分析词条不匹配" }
                require(item.getString("status") in setOf("green", "yellow", "red", "uncertain"))
                if (attempt.optJSONObject("result") == null) {
                    attempt.put("result", JSONObject().put("status", item.getString("status"))
                        .put("note", item.optString("note").take(4000))
                        .put("error_tags", item.optJSONArray("error_tags") ?: JSONArray()))
                    added++
                }
            }
            batch.put("summary", incoming.optString("summary").take(12000))
            batch.put("reinforcement", incoming.optString("reinforcement").take(12000))
            val knownWords = root.words().mapTo(HashSet()) { it.wordText().lowercase(Locale.ROOT) }
            val candidates = root.getJSONArray("candidates")
            knownWords.addAll(candidates.strings().map { it.lowercase(Locale.ROOT) })
            incoming.optJSONArray("candidates")?.let { list ->
                require(list.length() <= 2000)
                list.strings().forEach { raw ->
                    val word = raw.trim()
                    if (word.matches(Regex("[A-Za-z][A-Za-z'\\-]{0,47}")) && knownWords.add(word.lowercase(Locale.ROOT))) {
                        candidates.put(word)
                    }
                }
            }
            // Prioritize targeted AI candidates, then use the published ranked vocabulary to keep the pool full.
            val shortage = (POOL_SIZE - root.activeWords().size - candidates.length()).coerceAtLeast(0)
            fallbackWords.asSequence().filter { it.matches(Regex("[A-Za-z][A-Za-z'-]{0,47}")) }
                .filter { knownWords.add(it.lowercase(Locale.ROOT)) }.take(shortage).forEach { candidates.put(it) }
            refill(root)
        }
        return added
    }

    private fun refill(root: JSONObject) {
        val words = root.getJSONArray("words")
        var capacity = POOL_SIZE - root.activeWords().size
        val candidates = root.getJSONArray("candidates").strings().toMutableList()
        while (capacity > 0 && candidates.isNotEmpty()) {
            val word = candidates.removeAt(0)
            val id = root.getInt("next_word_id")
            root.put("next_word_id", id + 1)
            words.put(JSONObject().put("word_id", id).put("word", word).put("attempts", JSONArray()))
            capacity--
        }
        root.put("candidates", JSONArray(candidates))
    }
}

/** Small ZIP chunks avoid a single enormous request. The manifest is published last. */
private class PronunciationCloud(context: Context) {
    private val vault = ListeningVault(context)
    private val base = "https://api.github.com/repos/z2846852/english"
    private fun token(): String = vault.read() ?: error("请先配置 English GitHub PAT")

    private fun request(method: String, suffix: String, token: String, body: JSONObject? = null): String? {
        val connection = URL(base + suffix).openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.requestMethod = method
            connection.connectTimeout = 15000
            connection.readTimeout = 60000
            connection.setRequestProperty("Authorization", "Bearer " + token)
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            body?.let {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { out -> out.write(it.toString().toByteArray(Charsets.UTF_8)) }
            }
            val code = connection.responseCode
            if (code == 404 && method == "GET") return null
            check(code in 200..299) { "GitHub HTTP " + code }
            return connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    private fun verify(token: String) {
        val repo = JSONObject(request("GET", "", token) ?: error("无法访问 English 仓库"))
        check(repo.getString("full_name").equals("z2846852/english", true) && repo.optBoolean("private")) {
            "只允许向私有 English 仓库传输录音"
        }
    }

    private fun put(token: String, path: String, bytes: ByteArray) {
        val body = JSONObject().put("branch", "main").put("message", "Replay pronunciation submission")
            .put("content", Base64.encodeToString(bytes, Base64.NO_WRAP))
        request("PUT", "/contents/" + path, token, body)
    }

    suspend fun upload(store: PronunciationStore, progress: (String) -> Unit): String = withContext(Dispatchers.IO) {
        val id = store.prepareBatch() ?: return@withContext "没有待上传录音"
        val token = token()
        verify(token)
        val path = REMOTE_ROOT + "/submissions/" + id
        val existing = request("GET", "/contents/" + path + "?ref=main", token)?.let {
            JSONArray(it).rows().mapTo(HashSet()) { item -> item.getString("name") }
        } ?: emptySet()
        val pairs = store.snapshot().allAttempts().filter { (_, a) -> a.optString("batch_id") == id }
        require(pairs.isNotEmpty()) { "空批次" }
        val manifest = JSONArray()
        val groups = pairs.chunked(CHUNK_SIZE)
        for ((index, group) in groups.withIndex()) {
            currentCoroutineContext().ensureActive()
            val chunk = "chunk-%03d.zip".format(Locale.ROOT, index + 1)
            val out = ByteArrayOutputStream()
            ZipOutputStream(out).use { zip ->
                for ((word, attempt) in group) {
                    val attemptId = attempt.getString("attempt_id")
                    val name = attemptId + ".wav"
                    manifest.put(JSONObject().put("attempt_id", attemptId)
                        .put("word_id", word.wordId()).put("word", word.wordText())
                        .put("transcript", attempt.optString("transcript"))
                        .put("reference_played", attempt.optBoolean("reference_played"))
                        .put("created_at", attempt.getString("created_at"))
                        .put("chunk", chunk).put("audio", name))
                    if (chunk !in existing) {
                        zip.putNextEntry(ZipEntry(name))
                        store.audioFile(attemptId).inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                }
            }
            if (chunk !in existing) put(token, path + "/" + chunk, out.toByteArray())
            withContext(Dispatchers.Main) { progress("正在上传 " + (index + 1) + "/" + groups.size + " 包") }
        }
        if ("manifest.json" !in existing) {
            val data = JSONObject().put("schema_version", 1).put("batch_id", id).put("attempts", manifest)
            put(token, path + "/manifest.json", data.toString(2).toByteArray(Charsets.UTF_8))
        }
        store.markUploaded(id)
        "已上传 " + pairs.size + " 条录音 · " + id.take(8) + "。请让 Dot 分析后同步结果"
    }

    private fun readJson(token: String, path: String): JSONObject? {
        val response = request("GET", "/contents/" + path + "?ref=main", token) ?: return null
        val envelope = JSONObject(response)
        require(envelope.optString("encoding") == "base64") { "分析文件过大或格式不支持" }
        val raw = Base64.decode(envelope.getString("content"), Base64.DEFAULT)
        require(raw.size <= 700000) { "JSON 文件超过 700 KB" }
        return JSONObject(String(raw, Charsets.UTF_8))
    }

    suspend fun pull(store: PronunciationStore): String = withContext(Dispatchers.IO) {
        val token = token()
        verify(token)
        val state = store.snapshot()
        val uploaded = state.batches().filter { it.optBoolean("uploaded") }
        val pending = state.allAttempts().filter { (_, a) -> a.optJSONObject("result") == null }
            .mapTo(HashSet()) { (_, a) -> a.optString("batch_id") }
        // Also check the newest batch for candidate/summary updates; old completed batches remain local.
        val batchIds = uploaded.map { it.getString("batch_id") }.filter { it in pending || it == uploaded.lastOrNull()?.optString("batch_id") }
        var imported = 0
        var found = 0
        var fallback: List<String>? = null
        for (id in batchIds) {
            currentCoroutineContext().ensureActive()
            val result = readJson(token, REMOTE_ROOT + "/results/" + id + ".json") ?: continue
            if (fallback == null) fallback = runCatching {
                val roster = readJson(token, "content/vocabulary/ngsl-derived-top3000-v1.json") ?: return@runCatching emptyList()
                roster.getJSONArray("words").rows().sortedBy { it.getInt("rank") }.map { it.getString("word") }
            }.getOrDefault(emptyList())
            imported += store.importResult(id, result, fallback.orEmpty())
            found++
        }
        if (found == 0) "暂未找到待同步的分析结果" else "同步完成 · 新增 " + imported + " 条发音分析"
    }
}

/** Real 16 kHz mono PCM, not speech-to-text. Record at most eight seconds per word. */
@Suppress("MissingPermission")
private suspend fun recordPronunciation(
    stop: AtomicBoolean,
    autoStop: Boolean,
    onLevel: (Float) -> Unit,
): ByteArray = withContext(Dispatchers.IO) {
    val minimum = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
    require(minimum > 0) { "设备不支持录音格式" }
    val recorder = AudioRecord(MediaRecorder.AudioSource.MIC, SAMPLE_RATE,
        AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum, 4096))
    val pcm = ByteArrayOutputStream()
    val samples = ShortArray(512)
    var total = 0
    var voiceFrames = 0
    var silentFrames = 0
    try {
        check(recorder.state == AudioRecord.STATE_INITIALIZED) { "无法初始化麦克风" }
        recorder.startRecording()
        check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "麦克风未开始录音" }
        while (!stop.get() && total < SAMPLE_RATE * 8) {
            currentCoroutineContext().ensureActive()
            val count = recorder.read(samples, 0, minOf(samples.size, SAMPLE_RATE * 8 - total))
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
            if (rms >= 0.015f) { voiceFrames += count; silentFrames = 0 }
            else if (voiceFrames > 0) silentFrames += count
            withContext(Dispatchers.Main) { onLevel((rms * 8f).coerceIn(0f, 1f)) }
            if (autoStop && voiceFrames >= SAMPLE_RATE / 8 && silentFrames >= SAMPLE_RATE * 3 / 4) break
        }
    } finally {
        runCatching { if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop() }
        recorder.release()
    }
    require(total >= SAMPLE_RATE / 10) { "录音太短，请重录" }
    val data = pcm.toByteArray()
    val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
    header.put("RIFF".toByteArray(Charsets.US_ASCII)).putInt(36 + data.size)
        .put("WAVEfmt ".toByteArray(Charsets.US_ASCII)).putInt(16).putShort(1.toShort()).putShort(1.toShort())
        .putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2).putShort(2.toShort()).putShort(16.toShort())
        .put("data".toByteArray(Charsets.US_ASCII)).putInt(data.size)
    header.array() + data
}

private fun statusText(status: String): String = when (status) {
    "green" -> "通过"; "yellow" -> "轻微偏差"; "red" -> "明显错误"
    "uncertain" -> "不确定"; "pending" -> "待分析"; "recorded" -> "待上传"; else -> "待录音"
}
private fun statusColor(status: String): Color = when (status) {
    "green" -> Color(0xFFB9E8BC); "yellow" -> Color(0xFFFFE29B); "red" -> Color(0xFFF4B4B4)
    "pending" -> Color(0xFFB8D7FA); "recorded" -> Color(0xFFDBC5F2)
    "uncertain" -> Color(0xFFD5D7DA); else -> Color(0xFFE5E7EB)
}

@Composable
internal fun PronunciationPoolDialog(onClose: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val opened = remember(context) { runCatching { PronunciationStore(context) } }
    val store = opened.getOrNull()
    if (store == null) {
        AlertDialog(onDismissRequest = onClose, title = { Text("发音记录读取失败") },
            text = { Text("本地文件保留，未重置。") }, confirmButton = { TextButton(onClick = onClose) { Text("返回") } })
        return
    }
    val cloud = remember(context) { PronunciationCloud(context) }
    val prefs = remember(context) { context.getSharedPreferences("pronunciation_v1_settings", Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()
    var view by remember(store) { mutableStateOf(store.snapshot()) }
    var tab by remember { mutableStateOf("active") }
    var selected by remember { mutableStateOf(view.activeWords().firstOrNull { it.wordId() == prefs.getInt("selected", 0) }?.wordId() ?: view.activeWords().firstOrNull { it.latest() == null }?.wordId() ?: view.activeWords().firstOrNull()?.wordId() ?: 0) }
    val listState = rememberLazyListState()
    var transcript by remember { mutableStateOf("") }
    var autoReference by remember { mutableStateOf(prefs.getBoolean("reference", true)) }
    var autoNext by remember { mutableStateOf(prefs.getBoolean("next", true)) }
    var busy by remember { mutableStateOf(false) }
    var recording by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var levels by remember { mutableStateOf(List(48) { 0f }) }
    val stop = remember { AtomicBoolean(false) }
    var tts by remember { mutableStateOf<TextToSpeech?>(null) }
    var ttsReady by remember { mutableStateOf(false) }
    var ttsSpeaking by remember { mutableStateOf(false) }
    var playedId by remember { mutableStateOf(0) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    val handler = remember { Handler(Looper.getMainLooper()) }
    val active = view.activeWords()
    val completed = view.completedWords()
    val current = view.words().firstOrNull { it.wordId() == selected }
    val pendingCount = view.allAttempts().count { (_, a) -> a.optJSONObject("result") == null }
    val unsentCount = view.allAttempts().count { (_, a) ->
        val id = a.optString("batch_id")
        id.isBlank() || view.batches().none { it.optString("batch_id") == id && it.optBoolean("uploaded") }
    }

    fun playReference() {
        val word = current ?: return
        if (!ttsReady || recording) { message = "本机英文 TTS 尚未就绪"; return }
        player?.release(); player = null
        val id = word.wordId().toString() + ":" + UUID.randomUUID()
        val code = tts?.speak(word.wordText(), TextToSpeech.QUEUE_FLUSH, null, id)
        if (code == TextToSpeech.SUCCESS) ttsSpeaking = true
        else message = "本机英文发音播放失败"
    }

    DisposableEffect(context) {
        val engine = TextToSpeech(context) { status ->
            handler.post {
                if (status == TextToSpeech.SUCCESS) {
                    val result = tts?.setLanguage(Locale.US)
                    ttsReady = result != null && result >= TextToSpeech.LANG_AVAILABLE
                }
            }
        }
        tts = engine
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                handler.post { playedId = utteranceId?.substringBefore(':')?.toIntOrNull() ?: 0; ttsSpeaking = true }
            }
            override fun onDone(utteranceId: String?) { handler.post { ttsSpeaking = false } }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { handler.post { ttsSpeaking = false } }
        })
        onDispose {
            stop.set(true)
            engine.stop(); engine.shutdown()
            player?.release()
        }
    }
    LaunchedEffect(selected, autoReference, ttsReady, tab) {
        if (autoReference && ttsReady && tab == "active" && !recording) playReference()
    }

    fun select(id: Int) {
        if (recording || busy) return
        tts?.stop(); ttsSpeaking = false
        player?.release(); player = null
        selected = id
        if (tab == "active") prefs.edit().putInt("selected", id).apply()
        transcript = ""
        playedId = 0
        levels = List(48) { 0f }
    }
    fun next() {
        if (active.isEmpty()) return
        val index = active.indexOfFirst { it.wordId() == selected }
        val following = active.drop(index + 1).firstOrNull { word ->
            val status = view.displayStatus(word)
            status in setOf("new", "red", "yellow", "uncertain")
        } ?: active.drop(index + 1).firstOrNull()
        if (following != null) select(following.wordId())
        else message = "已到训练池末尾，可点格子或上传录音"
    }
    fun startRecording() {
        val word = current ?: return
        if (recording || busy || ttsSpeaking || word.outcome() == "green") return
        val id = word.wordId()
        val text = transcript
        val reference = playedId == id
        player?.release(); player = null
        recording = true
        message = ""
        stop.set(false)
        levels = List(48) { 0f }
        scope.launch {
            var saved = false
            try {
                val wav = recordPronunciation(stop, autoNext) { level -> levels = levels.drop(1) + level }
                withContext(Dispatchers.IO) { store.addAttempt(id, text, reference, wav) }
                view = store.snapshot()
                message = "已保存 #" + id
                saved = true
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { message = "录音失败：" + (e.message ?: "未知错误") }
            finally { recording = false }
            if (saved && autoNext) next()
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startRecording() else message = "未授权麦克风，无法录入"
    }
    fun playAttempt(attempt: JSONObject) {
        if (recording) return
        try {
            tts?.stop(); ttsSpeaking = false
            player?.release(); player = null
            val file = store.audioFile(attempt.getString("attempt_id"))
            check(file.isFile) { "本地录音不可用" }
            val media = MediaPlayer()
            player = media
            media.setDataSource(file.absolutePath)
            media.prepare()
            media.start()
        } catch (e: Exception) {
            player?.release(); player = null
            message = e.message ?: "播放失败"
        }
    }
    fun switchTab(value: String) {
        if (busy || recording) return
        tab = value
        if (value == "active") select(active.firstOrNull { it.wordId() == prefs.getInt("selected", 0) }?.wordId() ?: active.firstOrNull()?.wordId() ?: 0)
        if (value == "completed") select(completed.lastOrNull()?.wordId() ?: 0)
    }

    Dialog(onDismissRequest = { if (!busy && !recording) onClose() },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
        Scaffold(topBar = {
            Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("发音消消乐", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                TextButton(onClick = onClose, enabled = !busy && !recording) { Text("返回") }
            }
        }) { padding ->
            LazyColumn(Modifier.fillMaxSize().padding(padding).padding(horizontal = 12.dp),
                state = listState,
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(selected = tab == "active", onClick = { switchTab("active") }, enabled = !busy && !recording,
                            label = { Text("训练 " + active.size + "/360") })
                        FilterChip(selected = tab == "completed", onClick = { switchTab("completed") }, enabled = !busy && !recording,
                            label = { Text("已完成 " + completed.size) })
                        FilterChip(selected = tab == "overview", onClick = { switchTab("overview") }, enabled = !busy && !recording,
                            label = { Text("总览") })
                    }
                    if (active.size < POOL_SIZE) Text("候选词不足 " + (POOL_SIZE - active.size) + " 个，请 Dot 生成补充词。")
                    Text("待上传 " + unsentCount + " 条 · 未分析 " + pendingCount + " 条", style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(enabled = !busy && !recording && unsentCount > 0, onClick = {
                            busy = true
                            scope.launch {
                                try { message = cloud.upload(store) { message = it } }
                                catch (e: CancellationException) { throw e }
                                catch (e: Exception) { message = "上传失败：" + (e.message ?: "未知错误") + "；本地保留" }
                                finally { view = store.snapshot(); busy = false }
                            }
                        }, modifier = Modifier.weight(1f)) { Text("上传录音") }
                        OutlinedButton(enabled = !busy && !recording, onClick = {
                            busy = true
                            scope.launch {
                                try { message = cloud.pull(store) }
                                catch (e: CancellationException) { throw e }
                                catch (e: Exception) { message = "同步失败：" + (e.message ?: "未知错误") }
                                finally {
                                    view = store.snapshot()
                                    busy = false
                                    if (tab == "active" && view.activeWords().none { it.wordId() == selected })
                                        select(view.activeWords().firstOrNull()?.wordId() ?: 0)
                                }
                            }
                        }, modifier = Modifier.weight(1f)) { Text("同步分析") }
                    }
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodySmall)
                }
                if (tab != "overview" && current != null) {
                    item {
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text("#" + current.wordId().toString().padStart(3, '0') + " · " + statusText(view.displayStatus(current)),
                                            style = MaterialTheme.typography.labelMedium)
                                        Text(current.wordText(), style = MaterialTheme.typography.headlineMedium)
                                    }
                                    TextButton(onClick = { playReference() }, enabled = !recording && !busy && ttsReady) { Text("标准发音") }
                                }
                                if (tab == "active" && current.outcome() != "green") {
                                    OutlinedTextField(value = transcript, onValueChange = { transcript = it },
                                        enabled = !busy && !recording, singleLine = true,
                                        label = { Text("输入法识别结果（可选）") }, modifier = Modifier.fillMaxWidth())
                                    val waveformColor = MaterialTheme.colorScheme.primary
                                    Canvas(Modifier.fillMaxWidth().height(48.dp)) {
                                        val step = size.width / levels.size
                                        levels.forEachIndexed { i, level ->
                                            val h = (level * size.height / 2).coerceAtLeast(1f)
                                            val x = (i + .5f) * step
                                            drawLine(waveformColor, Offset(x, size.height / 2 - h),
                                                Offset(x, size.height / 2 + h), strokeWidth = step * .55f)
                                        }
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(enabled = !busy && !ttsSpeaking, onClick = {
                                            if (recording) stop.set(true)
                                            else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) startRecording()
                                            else permission.launch(Manifest.permission.RECORD_AUDIO)
                                        }, modifier = Modifier.weight(1f)) { Text(if (recording) "结束录音" else "录音 / 重录") }
                                        OutlinedButton(enabled = !recording && !busy, onClick = { next() }) { Text("下一词") }
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Checkbox(checked = autoReference, onCheckedChange = {
                                            autoReference = it; prefs.edit().putBoolean("reference", it).apply()
                                            if (!it) { tts?.stop(); ttsSpeaking = false }
                                        }, enabled = !recording && !busy)
                                        Text("自动标准音", style = MaterialTheme.typography.bodySmall)
                                        Checkbox(checked = autoNext, onCheckedChange = {
                                            autoNext = it; prefs.edit().putBoolean("next", it).apply()
                                        }, enabled = !recording && !busy)
                                        Text("静音结束 / 下一词", style = MaterialTheme.typography.bodySmall)
                                    }
                                    Text("标准音使用本机英语 TTS；录音必填。", style = MaterialTheme.typography.labelSmall)
                                }
                                current.latest()?.optJSONObject("result")?.let { result ->
                                    Text("最近分析：" + result.optString("note"), style = MaterialTheme.typography.bodyMedium)
                                    val tags = result.optJSONArray("error_tags")?.strings().orEmpty()
                                    if (tags.isNotEmpty()) Text(tags.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                    item { Text("点击任意编号定位 · " + if (tab == "active") "绿词移入已完成" else "原词与录音永久保留", style = MaterialTheme.typography.labelMedium) }
                    val visible = if (tab == "active") active else completed
                    items(visible.chunked(10)) { row ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                            row.forEach { word ->
                                val status = view.displayStatus(word)
                                val label = "#" + word.wordId() + " " + word.wordText() + " " + statusText(status)
                                Box(Modifier.weight(1f).height(33.dp)
                                    .background(statusColor(status), RoundedCornerShape(5.dp))
                                    .then(if (selected == word.wordId()) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(5.dp)) else Modifier)
                                    .clickable(enabled = !recording && !busy) {
                                        select(word.wordId())
                                        scope.launch { listState.animateScrollToItem(1) }
                                    }
                                    .semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
                                    Text(word.wordId().toString(), color = Color(0xFF202124), style = MaterialTheme.typography.labelSmall,
                                        textAlign = TextAlign.Center, maxLines = 1)
                                }
                            }
                            repeat(10 - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                    item {
                        Text("历史录音 · " + current.attempts().size + " 次", style = MaterialTheme.typography.titleSmall)
                    }
                    items(current.attempts().asReversed(), key = { it.getString("attempt_id") }) { attempt ->
                        val result = attempt.optJSONObject("result")
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(8.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(attempt.getString("created_at").take(19).replace('T', ' '), modifier = Modifier.weight(1f),
                                        style = MaterialTheme.typography.labelSmall)
                                    TextButton(onClick = { playAttempt(attempt) }, enabled = !recording) { Text("回听") }
                                }
                                if (attempt.optString("transcript").isNotBlank()) Text("输入法：" + attempt.optString("transcript"))
                                Text(if (attempt.optBoolean("reference_played")) "听过参考音" else "独立录音", style = MaterialTheme.typography.labelSmall)
                                if (result != null) Text(statusText(result.optString("status")) + " · " + result.optString("note"))
                                else Text("未分析", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                } else if (tab != "overview") {
                    item { Text(if (tab == "completed") "暂无已完成词" else "训练池暂无词") }
                } else {
                    item {
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                Text("累计通过 " + completed.size + " 词", style = MaterialTheme.typography.titleLarge)
                                Text("累计录音 " + view.allAttempts().size + " 次 · 当前训练 " + active.size + " 词")
                                for (status in listOf("new","recorded","pending","yellow","red","uncertain")) {
                                    Text(statusText(status) + " " + active.count { view.displayStatus(it) == status })
                                }
                                val first = view.words().mapNotNull { it.attempts().firstOrNull()?.optJSONObject("result") }
                                val green = first.count { it.optString("status") == "green" }
                                Text("首次尝试通过率：" + if (first.isEmpty()) "暂无" else "$green/" + first.size + "（含听参考音的尝试）")
                                Text("候选词 " + view.getJSONArray("candidates").length())
                            }
                        }
                    }
                    item {
                        val tags = view.words().mapNotNull { it.latest()?.optJSONObject("result") }
                            .filter { it.optString("status") in setOf("yellow", "red") }
                            .flatMap { it.optJSONArray("error_tags")?.strings().orEmpty().distinct() }
                            .groupingBy { it }.eachCount().entries.sortedByDescending { it.value }
                        Text("当前弱点", style = MaterialTheme.typography.titleMedium)
                        if (tags.isEmpty()) Text("暂无可归纳的错误证据")
                        tags.forEach { Text(it.key + " · " + it.value + " 词") }
                    }
                    items(view.batches().filter { it.has("summary") }.asReversed()) { batch ->
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("批次 " + batch.getString("batch_id").take(8), style = MaterialTheme.typography.titleSmall)
                                Text(batch.optString("summary"))
                                Text("强化练习", style = MaterialTheme.typography.titleSmall)
                                Text(batch.optString("reinforcement").ifBlank { "暂无建议" })
                            }
                        }
                    }
                }
                item { Spacer(Modifier.height(24.dp)) }
            }
        }
    }
}
