package com.kienhoang.dualsubreplay.ui

import android.Manifest
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import com.kienhoang.dualsubreplay.assistant.AI_KEYS_PREFERENCES
import com.kienhoang.dualsubreplay.assistant.AiKeyStore
import com.kienhoang.dualsubreplay.assistant.AiProvider
import com.kienhoang.dualsubreplay.assistant.KeystoreSecretCipher
import com.kienhoang.dualsubreplay.assistant.SharedPreferencesSecretStorage
import com.kienhoang.dualsubreplay.assistant.StoredAiKey
import com.z2846852.mykit.voice.VoiceModule
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

@Composable
internal fun VoiceDemoDialog(onClose: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val target = remember { File(context.noBackupFilesDir, "voice-demo/latest.wav") }
    val models = remember { File(context.noBackupFilesDir, "voice-demo/zipformer-en") }
    val stop = remember { AtomicBoolean(false) }
    var recording by remember { mutableStateOf(false) }
    var autoStop by remember { mutableStateOf(true) }
    var level by remember { mutableStateOf("未录音") }
    var busy by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf("") }
    var clip by remember { mutableStateOf<VoiceModule.Clip?>(null) }
    var results by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var modelReady by remember { mutableStateOf(VoiceModule.modelReady(models)) }
    var downloadStatus by remember { mutableStateOf("") }
    var reference by remember { mutableStateOf("") }
    var geminiModel by remember { mutableStateOf(AiProvider.GEMINI.defaultModel) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    fun releasePlayer() { player?.release(); player = null }
    DisposableEffect(Unit) { onDispose { stop.set(true); releasePlayer() } }
    fun record() {
        if (recording || busy.isNotEmpty()) return
        releasePlayer()
        stop.set(false); recording = true; errorText = ""; level = "开始录音"
        clip = null; results = emptyMap()
        val automatic = autoStop
        scope.launch {
            try {
                clip = VoiceModule.record(target, stop, automatic) { v ->
                    level = "${v.dbfs.roundToInt()} dBFS · 静音 ${v.silenceMs} ms"
                }
                level = "录音完成"
            } catch (cancel: CancellationException) { throw cancel }
            catch (e: Exception) { errorText = e.message ?: "录音失败" }
            finally { recording = false }
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) record() else errorText = "需要麦克风权限"
    }
    fun recognize(label: String, work: suspend (VoiceModule.Clip) -> String) {
        val sample = clip ?: return
        if (busy.isNotEmpty() || recording) return
        releasePlayer(); busy = label; errorText = ""
        scope.launch {
            val start = SystemClock.elapsedRealtime()
            try {
                val text = work(sample)
                results = results + (label to "${text.ifBlank { "（无识别文本）" }}\n耗时 ${SystemClock.elapsedRealtime()-start} ms")
            } catch (_: TimeoutCancellationException) {
                results = results + (label to "超时：系统可能不支持音频注入")
            } catch (cancel: CancellationException) { throw cancel }
            catch (e: Exception) { results = results + (label to "失败：${e.message ?: e.javaClass.simpleName}") }
            catch (e: LinkageError) { results = results + (label to "本地引擎加载失败：${e.javaClass.simpleName}") }
            finally { busy = "" }
        }
    }
    val ready = clip != null && !recording && busy.isEmpty()
    Dialog(onDismissRequest = { if (!recording && busy.isEmpty()) onClose() },
        properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("语音模块 Demo", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    TextButton(onClick = onClose, enabled = !recording && busy.isEmpty()) { Text("关闭") }
                }
                Text("录一次英文，分别测试四种识别。只在点击 Gemini 后向 Google 发送音频。系统服务可能忽略 PCM 注入，请保持安静并核对原声。")
                OutlinedTextField(reference, { reference = it }, modifier = Modifier.fillMaxWidth(),
                    label = { Text("参考原句（可选，仅人工核对）") })
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(autoStop, { autoStop = it }, enabled = !recording)
                    Text("1 秒静音自动停止（RMS 实验）")
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        if (recording) stop.set(true)
                        else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) record()
                        else permission.launch(Manifest.permission.RECORD_AUDIO)
                    }, enabled = busy.isEmpty()) { Text(if (recording) "停止录音" else "开始录音") }
                    TextButton(enabled = ready, onClick = {
                        try {
                            if (player != null) releasePlayer()
                            else {
                                val mp = MediaPlayer()
                                player = mp
                                mp.setDataSource(requireNotNull(clip).wav.absolutePath)
                                mp.setOnCompletionListener { releasePlayer() }
                                mp.prepare(); mp.start()
                            }
                        } catch (e: Exception) { releasePlayer(); errorText = e.message ?: "回放失败" }
                    }) { Text(if (player == null) "回听原声" else "停止回放") }
                }
                Text(level + (clip?.let { " · ${it.durationMs} ms" } ?: ""))
                if (errorText.isNotBlank()) Text(errorText, color = MaterialTheme.colorScheme.error)
                if (busy.isNotEmpty()) Text("处理中：$busy")
                VoiceResultCard("Android 系统默认", "可能联网，不保证 Google；需要 Android 13+ 音频注入。", results["系统默认"]) {
                    Button(enabled = ready, onClick = { recognize("系统默认") { VoiceModule.system(context, it, false) } }) { Text("系统默认识别") }
                }
                VoiceResultCard("Android 本机离线", "需要系统离线英语包及音频注入支持。", results["系统离线"]) {
                    Button(enabled = ready, onClick = { recognize("系统离线") { VoiceModule.system(context, it, true) } }) { Text("系统离线识别") }
                }
                VoiceResultCard("Sherpa-ONNX · Zipformer en-20M", if (modelReady) "模型已安装 · 离线运行" else "首次需下载约 45 MB。", results["Zipformer"]) {
                    if (!modelReady) Button(enabled = busy.isEmpty() && !recording, onClick = {
                        busy = "下载模型"; errorText = ""
                        scope.launch {
                            try { VoiceModule.installModel(models) { downloadStatus = it }; modelReady = VoiceModule.modelReady(models) }
                            catch (cancel: CancellationException) { throw cancel }
                            catch (e: Exception) { errorText = e.message ?: "下载失败" }
                            finally { busy = "" }
                        }
                    }) { Text("下载模型") }
                    if (downloadStatus.isNotBlank()) Text(downloadStatus)
                    Button(enabled = ready && modelReady, onClick = { recognize("Zipformer") { VoiceModule.zipformer(models, it) } }) { Text("Zipformer 识别") }
                }
                VoiceResultCard("Gemini · 原始音频转写", "复用 AI 助手的 Gemini Key；可能占用云额度。", results["Gemini"]) {
                    OutlinedTextField(geminiModel, { geminiModel = it }, modifier = Modifier.fillMaxWidth(),
                        label = { Text("模型") }, singleLine = true, enabled = busy.isEmpty())
                    Button(enabled = ready, onClick = {
                        val model = geminiModel.trim()
                        recognize("Gemini") { sample ->
                            val key = withContext(Dispatchers.IO) {
                                val store = AiKeyStore(SharedPreferencesSecretStorage(context.getSharedPreferences(AI_KEYS_PREFERENCES, 0)), KeystoreSecretCipher())
                                val provider = AiProvider.GEMINI
                                val id = store.inUse(provider) ?: store.keys(provider).firstOrNull()?.id
                                    ?: throw IllegalStateException("请在 AI 助手配置 Gemini Key")
                                (store.load(provider, id) as? StoredAiKey.Found)?.key ?: throw IllegalStateException("Gemini Key 无法读取")
                            }
                            VoiceModule.gemini(sample, key, model)
                        }
                    }) { Text("上传音频并识别") }
                }
                TextButton(enabled = !recording && busy.isEmpty(), onClick = {
                    releasePlayer(); target.delete(); clip = null; results = emptyMap(); level = "已删除本次录音"
                }) { Text("删除本次录音") }
            }
        }
    }
}

@Composable
private fun VoiceResultCard(title: String, detail: String, result: String?, controls: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(detail)
            controls()
            SelectionContainer { Text(result ?: "尚未测试") }
        }
    }
}
