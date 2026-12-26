package com.z2846852.mykit.voice

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Base64
import androidx.annotation.RequiresApi
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.log10
import kotlin.math.sqrt

/** Explicitly recorded 16 kHz mono PCM; no microphone access until caller requests it. */
object VoiceModule {
    const val RATE = 16000
    private const val MAX_SECONDS = 25
    data class Clip(val pcm: ByteArray, val wav: File) {
        val durationMs: Long get() = pcm.size.toLong() * 1000 / (RATE * 2)
        fun samples(): FloatArray {
            val b = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
            return FloatArray(pcm.size / 2) { b.short / 32768f }
        }
    }
    data class Level(val dbfs: Double, val speechSeen: Boolean, val silenceMs: Long)

    @SuppressLint("MissingPermission")
    suspend fun record(
        target: File, stop: AtomicBoolean, autoStop: Boolean,
        onLevel: (Level) -> Unit = {},
    ): Clip = withContext(Dispatchers.IO) {
        val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        require(min > 0) { "设备不支持 16kHz PCM" }
        val recorder = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, 6400))
        val output = ByteArrayOutputStream()
        val chunk = ShortArray(320)
        var voicedFrames = 0
        var quietFrames = 0
        var seen = false
        try {
            check(recorder.state == AudioRecord.STATE_INITIALIZED) { "录音初始化失败" }
            recorder.startRecording()
            check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "麦克风未开始录音" }
            while (!stop.get() && output.size() < RATE * 2 * MAX_SECONDS) {
                currentCoroutineContext().ensureActive()
                val n = recorder.read(chunk, 0, chunk.size)
                check(n > 0) { "录音读取失败: $n" }
                var energy = 0.0
                for (i in 0 until n) {
                    val v = chunk[i].toInt()
                    output.write(v and 255); output.write((v shr 8) and 255)
                    energy += (v / 32768.0) * (v / 32768.0)
                }
                val db = 20 * log10(sqrt(energy / n).coerceAtLeast(0.000001))
                if (db >= -42.0) { voicedFrames += n; quietFrames = 0 }
                else quietFrames += n
                if (voicedFrames >= RATE / 5) seen = true
                onLevel(Level(db, seen, quietFrames.toLong() * 1000 / RATE))
                if (autoStop && seen && quietFrames >= RATE && output.size() >= RATE * 2) break
            }
        } finally {
            runCatching { recorder.stop() }; recorder.release()
        }
        val pcm = output.toByteArray()
        require(pcm.size >= RATE / 2) { "录音太短" }
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.writeBytes(wavBytes(pcm))
        check(tmp.renameTo(target)) { "保存录音失败" }
        Clip(pcm, target)
    }

    fun wavBytes(pcm: ByteArray): ByteArray {
        val b = ByteBuffer.allocate(44 + pcm.size).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVEfmt ".toByteArray())
        b.putInt(16).putShort(1).putShort(1).putInt(RATE).putInt(RATE * 2)
        b.putShort(2).putShort(16).put("data".toByteArray()).putInt(pcm.size).put(pcm)
        return b.array()
    }

    /** Android 13+ audio injection. Service implementations may ignore the supplied PCM. */
    suspend fun system(context: Context, clip: Clip, offline: Boolean): String {
        // Replay host compatibility: keep the true SDK gate outside asynchronous callbacks.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            throw IllegalStateException("同录音对比要求 Android 13+")
        }
        return systemApi33(context, clip, offline)
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private suspend fun systemApi33(context: Context, clip: Clip, offline: Boolean): String = withContext(Dispatchers.Main) {
        check(if (offline) SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
            else SpeechRecognizer.isRecognitionAvailable(context)) { "系统未提供该识别服务" }
        val raw = withContext(Dispatchers.IO) {
            File.createTempFile("voice-", ".pcm", context.cacheDir).apply { writeBytes(clip.pcm) }
        }
        val fd = ParcelFileDescriptor.open(raw, ParcelFileDescriptor.MODE_READ_ONLY)
        val recognizer = try {
            if (offline) SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            else SpeechRecognizer.createSpeechRecognizer(context)
        } catch (e: Exception) { fd.close(); raw.delete(); throw e }
        try {
            withTimeout(30000) {
                suspendCancellableCoroutine { cont ->
                    fun finish(text: String?, error: String?) {
                        if (!cont.isActive) return
                        if (error != null) cont.resumeWithException(IllegalStateException(error))
                        else cont.resume(text.orEmpty())
                    }
                    val segments = mutableListOf<String>()
                    recognizer.setRecognitionListener(object : RecognitionListener {
                        override fun onReadyForSpeech(params: Bundle?) {}
                        override fun onBeginningOfSpeech() {}
                        override fun onRmsChanged(rmsdB: Float) {}
                        override fun onBufferReceived(buffer: ByteArray?) {}
                        override fun onEndOfSpeech() {}
                        override fun onError(error: Int) = finish(null, "系统识别错误 $error（可能不支持音频注入或语言包）")
                        override fun onResults(results: Bundle?) = finish(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: segments.joinToString(" "), null)
                        override fun onPartialResults(partialResults: Bundle?) {}
                        override fun onEvent(eventType: Int, params: Bundle?) {}
                        override fun onSegmentResults(segmentResults: Bundle) {
                            segmentResults.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let(segments::add)
                        }
                        override fun onEndOfSegmentedSession() = finish(segments.joinToString(" "), null)
                    })
                    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
                        .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, offline)
                        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, fd)
                        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, RATE)
                        .putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
                    try { recognizer.startListening(intent) }
                    catch (e: Exception) { finish(null, e.message ?: "无法启动系统识别") }
                }
            }
        } finally {
            runCatching { recognizer.cancel() }; recognizer.destroy()
            fd.close(); raw.delete()
        }
    }

    private const val MODEL_ROOT = "https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-en-20M-2023-02-17/resolve/d42f2d9f7ca24806fb667456a18a9f1b60f70d16/"
    private val modelFiles = listOf("encoder-epoch-99-avg-1.int8.onnx", "decoder-epoch-99-avg-1.onnx", "joiner-epoch-99-avg-1.int8.onnx", "tokens.txt")
    fun modelReady(dir: File): Boolean = modelFiles.all { File(dir, it).isFile && File(dir, it).length() > 0 }

    /** User-triggered model installation; only model data, never speech, goes to the download host. */
    suspend fun installModel(dir: File, progress: (String) -> Unit) = withContext(Dispatchers.IO) {
        dir.mkdirs()
        for ((i, name) in modelFiles.withIndex()) {
            currentCoroutineContext().ensureActive()
            val target = File(dir, name)
            if (target.isFile && target.length() > 0) continue
            val tmp = File(dir, "$name.part")
            val connection = URL(MODEL_ROOT + name).openConnection() as HttpURLConnection
            connection.connectTimeout = 20000; connection.readTimeout = 30000
            try {
                check(connection.responseCode == 200) { "模型下载 HTTP ${connection.responseCode}" }
                val expected = connection.contentLengthLong
                var received = 0L
                connection.inputStream.use { input -> tmp.outputStream().use { out ->
                    val buf = ByteArray(65536)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n); received += n
                        progress("${i+1}/${modelFiles.size} ${received / 1024} KB")
                    }
                } }
                check(received > 0 && (expected < 0 || received == expected)) { "模型下载不完整" }
                check(tmp.renameTo(target)) { "模型落盘失败" }
            } finally { connection.disconnect(); tmp.delete() }
        }
    }

    suspend fun zipformer(dir: File, clip: Clip): String = withContext(Dispatchers.IO) {
        check(modelReady(dir)) { "请先下载 Zipformer 模型" }
        val transducer = OnlineTransducerModelConfig(
            encoder = File(dir, modelFiles[0]).absolutePath,
            decoder = File(dir, modelFiles[1]).absolutePath,
            joiner = File(dir, modelFiles[2]).absolutePath,
        )
        val model = OnlineModelConfig(
            transducer = transducer,
            tokens = File(dir, modelFiles[3]).absolutePath,
            numThreads = 2,
            debug = false,
        )
        val recognizer = OnlineRecognizer(
            config = OnlineRecognizerConfig(modelConfig = model, enableEndpoint = false),
        )
        try {
            val stream = recognizer.createStream()
            try {
                stream.acceptWaveform(clip.samples(), RATE)
                stream.acceptWaveform(FloatArray(RATE / 2), RATE)
                stream.inputFinished()
                while (recognizer.isReady(stream)) {
                    currentCoroutineContext().ensureActive()
                    recognizer.decode(stream)
                }
                recognizer.getResult(stream).text.trim()
            } finally { stream.release() }
        } finally { recognizer.release() }
    }

    /** Call only after explicit cloud upload action. API key stays in request header, never logs. */
    suspend fun gemini(clip: Clip, apiKey: String, model: String = "gemini-flash-lite-latest"): String = withContext(Dispatchers.IO) {
        require(apiKey.isNotBlank()) { "请先在宿主配置 Gemini Key" }
        require(model.matches(Regex("[A-Za-z0-9._-]+"))) { "无效模型名称" }
        val parts = JSONArray()
            .put(JSONObject().put("text", "Transcribe the English speech verbatim. Preserve grammatical mistakes, repeated words and fillers; do not correct, translate, summarize or guess missing words. Output only the transcript. If no speech is audible, output [inaudible]."))
            .put(JSONObject().put("inlineData", JSONObject().put("mimeType", "audio/wav")
                .put("data", Base64.encodeToString(wavBytes(clip.pcm), Base64.NO_WRAP))))
        val request = JSONObject().put("contents", JSONArray().put(JSONObject().put("parts", parts)))
        val conn = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent").openConnection() as HttpURLConnection
        conn.requestMethod = "POST"; conn.doOutput = true
        conn.connectTimeout = 15000; conn.readTimeout = 45000
        conn.setRequestProperty("Content-Type", "application/json")
        conn.setRequestProperty("x-goog-api-key", apiKey)
        try {
            conn.outputStream.use { it.write(request.toString().toByteArray(Charsets.UTF_8)) }
            val status = conn.responseCode
            check(status in 200..299) { "Gemini HTTP $status（检查模型、地区、Key 或额度）" }
            val response = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val result = response.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
            val text = if (result == null) "" else (0 until result.length()).mapNotNull { index ->
                result.optJSONObject(index)?.takeUnless { it.optBoolean("thought") }?.optString("text")?.takeIf { it.isNotBlank() }
            }.joinToString("\n").trim()
            check(text.isNotBlank()) { "Gemini 未返回转写文本" }
            text
        } finally { conn.disconnect() }
    }
}
