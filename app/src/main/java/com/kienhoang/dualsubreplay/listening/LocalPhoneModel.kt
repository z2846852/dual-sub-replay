package com.kienhoang.dualsubreplay.listening

import android.content.Context
import com.k2fsa.sherpa.onnx.*
import com.kienhoang.dualsubreplay.data.EnglishIpa
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

// Same unmodified anyspeech/zipa-small-crctc-500k (CC BY 4.0) and decoding settings as MyWork.
// The network path takes no audio, prompts, or GitHub credentials. Only fetch a pinned public pack.
internal object ZipaPack {
    const val URL = "https://github.com/z2846852/mywork/releases/download/voice-models-v1/VoicePhone-zipa-cr-small-500k.zip"
    const val SIZE = 70679276L
    private const val SHA = "9dca759b0463f16260e59ac2d854201a77641aa643c978d35d94e14daaf9f107"
    private val limits = mapOf("model.int8.onnx" to 150_000_000, "tokens.txt" to 2_000_000, "pack.json" to 65536)
    private fun hash(file: File): String {
        val sha = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                sha.update(buffer, 0, n)
            }
        }
        return sha.digest().joinToString("") { "%02x".format(it) }
    }

    fun verified(folder: File): Boolean = runCatching {
        val metadata = File(folder, "pack.json")
        require(metadata.length() in 1..65536L)
        val pack = JSONObject(metadata.readText())
        require(pack.getString("id") == "zipa-cr-small-500k")
        for (name in listOf("tokens.txt", "model.int8.onnx")) {
            val entry = pack.getJSONObject("files").getJSONObject(name)
            val file = File(folder, name)
            require(file.isFile && file.length() == entry.getLong("size") && hash(file) == entry.getString("sha256"))
        }
        true
    }.getOrDefault(false)

    private fun copy(input: InputStream, file: File, limit: Long, report: (Int) -> Unit = {}) {
        file.outputStream().buffered().use { output ->
            val buffer = ByteArray(65536)
            var total = 0L
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                total += n
                check(total <= limit)
                output.write(buffer, 0, n)
                report((total * 100 / limit).toInt())
            }
        }
    }

    fun install(input: InputStream, folder: File, report: (Int) -> Unit) {
        val temp = File(folder.parentFile, folder.name + ".tmp")
        val archive = File(folder.parentFile, folder.name + ".zip")
        try {
            copy(input, archive, SIZE, report)
            check(archive.length() == SIZE && hash(archive) == SHA)
            temp.deleteRecursively()
            check(temp.mkdir())
            ZipInputStream(archive.inputStream().buffered()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val cap = limits.getValue(entry.name)
                    val out = File(temp, entry.name)
                    check(!entry.isDirectory && !out.exists())
                    copy(zip, out, cap.toLong())
                }
            }
            check(verified(temp))
            if (folder.exists()) {
                if (verified(folder)) return
                check(folder.deleteRecursively())
            }
            check(temp.renameTo(folder))
        } finally {
            temp.deleteRecursively()
            archive.delete()
        }
    }

    fun recognize(folder: File, wav: ByteArray): List<String> {
        require(validPronunciationWav(wav, EXPRESSION_RECORD_SECONDS))
        val samples = ByteBuffer.wrap(wav, 44, wav.size - 44).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        require(samples.remaining() >= 1600)
        val pcm = FloatArray(samples.remaining()) { samples.get() / 32768f }
        val config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80, dither = 0.0f),
            modelConfig = OfflineModelConfig(
                zipformerCtc = OfflineZipformerCtcModelConfig(model = File(folder, "model.int8.onnx").absolutePath),
                tokens = File(folder, "tokens.txt").absolutePath,
                numThreads = 2, debug = false, provider = "cpu",
            ),
            decodingMethod = "greedy_search",
        )
        val decoder = OfflineRecognizer(config = config)
        try {
            val stream = decoder.createStream()
            try {
                stream.acceptWaveform(pcm, SAMPLE_RATE)
                decoder.decode(stream)
                return decoder.getResult(stream).tokens.map { it.trim().replace("▁", "") }
                    .filter { it.isNotBlank() && !it.startsWith("<") && !it.startsWith("[") && it != "|" && it != "-" }
            } finally { stream.release() }
        } finally { decoder.release() }
    }
}

internal data class PhoneState(
    val installed: Boolean = false, val enabled: Boolean = false,
    val progress: Int? = null, val problem: String = "",
    val pending: Set<String> = emptySet(), val failures: Map<String, String> = emptyMap(),
)

internal object LocalPhoneModel {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val decoder = Mutex()
    private val current = MutableStateFlow(PhoneState())
    val state = current.asStateFlow()
    private var initialized = false
    private var download: Job? = null
    private fun folder(context: Context) = File(context.noBackupFilesDir, "zipa-500k-v1")
    private fun prefs(context: Context) = context.getSharedPreferences("practice_phones", Context.MODE_PRIVATE)

    @Synchronized fun initialize(context: Context) {
        if (initialized) return
        initialized = true
        val app = context.applicationContext
        if (!folder(app).isDirectory) return
        current.update { it.copy(progress = 100) }
        scope.launch {
            val valid = ZipaPack.verified(folder(app))
            current.update { it.copy(installed = valid, enabled = valid && prefs(app).getBoolean("on", true),
                progress = null, problem = if (valid) "" else "模型校验失败，请重新下载") }
        }
    }

    fun enable(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean("on", on).apply()
        current.update { it.copy(enabled = it.installed && on) }
    }

    @Synchronized fun install(context: Context) {
        if (download?.isActive == true || current.value.progress != null || current.value.installed) return
        val app = context.applicationContext
        current.update { it.copy(progress = 0, problem = "") }
        download = scope.launch {
            try {
                check(app.noBackupFilesDir.usableSpace > 220_000_000L) { "空间不足" }
                val client = OkHttpClient.Builder().callTimeout(10, TimeUnit.MINUTES).build()
                client.newCall(Request.Builder().url(ZipaPack.URL).build()).execute().use { response ->
                    check(response.isSuccessful)
                    ZipaPack.install(response.body.byteStream(), folder(app)) { percent ->
                        ensureActive()
                        if (percent != current.value.progress) current.update { it.copy(progress = percent) }
                    }
                }
                prefs(app).edit().putBoolean("on", true).apply()
                current.update { it.copy(installed = true, enabled = true, progress = null) }
            } catch (e: Exception) {
                val problem = when {
                    e is CancellationException -> "已取消"
                    e.message == "空间不足" -> "本机空间不足，请预留 220 MB"
                    else -> "模型下载或校验失败，点击重试"
                }
                current.update { it.copy(progress = null, problem = problem) }
            }
        }
    }

    fun cancel() { download?.cancel() }

    @Synchronized fun analyze(context: Context, store: PronunciationStore, id: String) {
        if (!current.value.enabled || id in current.value.pending) return
        val app = context.applicationContext
        current.update { it.copy(pending = it.pending + id, failures = it.failures - id) }
        scope.launch {
            var failure: String? = null
            try {
                decoder.withLock {
                    if (!current.value.enabled) return@withLock
                    val (word, attempt) = store.snapshot().allAttempts().firstOrNull {
                        it.second.optString("attempt_id") == id
                    } ?: return@withLock
                    val bytes = store.readAudio(attempt)
                    EnglishIpa.warmUp()
                    val tokens = ZipaPack.recognize(folder(app), bytes)
                    if (broadPhones(tokens.joinToString("")).isEmpty()) {
                        failure = "未辨出清晰音素"
                        return@withLock
                    }
                    check(EnglishIpa.awaitReady(10_000))
                    val report = phoneReport(word.wordText(), tokens, EnglishIpa::of)
                    store.saveLocalPhones(id, attempt.getString("audio_sha256"), report)
                }
            } catch (_: LinkageError) {
                failure = "设备不支持此本地模型"
            } catch (_: Exception) {
                failure = "未能完成音素初检"
            } finally {
                current.update { s -> s.copy(pending = s.pending - id,
                    failures = failure?.let { (s.failures + (id to it)).entries.toList().takeLast(16)
                        .associate { entry -> entry.key to entry.value } } ?: s.failures) }
            }
        }
    }
}
