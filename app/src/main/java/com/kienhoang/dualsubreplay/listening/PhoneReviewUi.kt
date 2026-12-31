package com.kienhoang.dualsubreplay.listening

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.json.JSONObject

@Composable
internal fun PhoneReview(
    store: PronunciationStore?, text: String, attempt: JSONObject?,
    overview: PronunciationOverviewState?, enabled: Boolean,
) {
    val app = LocalContext.current.applicationContext
    val state by LocalPhoneModel.state.collectAsState()
    LaunchedEffect(app) { LocalPhoneModel.initialize(app) }
    val id = attempt?.optString("attempt_id").orEmpty()
    val local = attempt?.localPhones()
    val expression = store?.expressionMode == true
    val signal = remember(attempt, text, expression) { attempt?.wordSignals(text, expression) }
    val words = remember(text) { readingToken.findAll(text).map { it.value }.toList() }
    var open by remember(id, text) { mutableStateOf(false) }
    val checking = id in state.pending
    val canCheck = state.enabled && id.isNotBlank() && !checking && local == null && store != null
    val matched = signal?.local?.count { it == '=' } ?: 0
    val evaluated = signal?.local?.count { it != '.' } ?: 0
    val title = when {
        state.progress == 100 -> "正在校验音素模型"
        state.progress != null -> "音素模型下载中 ${state.progress}%"
        state.problem.isNotEmpty() -> state.problem
        checking -> "正在本机识别音素…"
        id in state.failures -> state.failures.getValue(id)
        local != null -> if (evaluated == 0) "本机已识别 · 缺少词典读音" else "本机吻合 $matched/$evaluated 词"
        !state.installed -> "本地音素初检 · 下载 71 MB"
        !state.enabled -> "本地音素初检 · 已关"
        canCheck -> "本机可补检此录音"
        else -> "本地音素初检 · 已开启"
    }
    Row(Modifier.fillMaxWidth().clickable(enabled, role = Role.Button) { open = true }
        .padding(vertical = 7.dp).testTag("local_phone_check"), verticalAlignment = Alignment.CenterVertically) {
        Text(title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(if (attempt != null) "逐词对照 ›" else "设置 ›", color = MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.labelMedium)
    }
    if (signal != null && local != null && signal.ai.isNotBlank()) {
        val lines = listOf(
            "本机吻合，AI 提醒" to words.indices.filter { i ->
                signal.local.getOrNull(i) == '=' && (i in signal.cues || signal.ai.getOrNull(i) == '!')
            },
            "本机有差异，盲听可辨" to words.indices.filter { i ->
                signal.local.getOrNull(i) in listOf('?', '+') && signal.ai.getOrNull(i) == '=' && i !in signal.cues
            },
        )
        for ((heading, slots) in lines) if (slots.isNotEmpty()) {
            Text(heading + " · " + slots.joinToString("、") { words[it] },
                style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
        }
    }
    if (!open) return
    var stay by remember { mutableStateOf(true) }
    var pendingCheck by remember { mutableStateOf(false) }
    LaunchedEffect(state.enabled, pendingCheck, id) {
        if (pendingCheck && canCheck && store != null) {
            pendingCheck = false
            LocalPhoneModel.analyze(app, store, id)
        }
    }
    AlertDialog(onDismissRequest = { open = false },
        title = { Text(if (attempt != null) "逐词对照" else "本地音素初检") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                if (state.progress != null) LinearProgressIndicator(
                    progress = { (state.progress ?: 0) / 100f }, modifier = Modifier.fillMaxWidth())
                if (attempt != null && signal != null && (local != null || signal.ai.isNotBlank())) {
                    if (local != null) Text("本机从原声识别，按词典估计分词。弱读、连读和口音都可能造成差异。")
                    if (signal.ai.isNotEmpty()) Text(if (signal.explicit) "AI · 评分反馈"
                        else "AI · 盲听文本对齐，待练词从反馈中提取。可辨不代表发音标准。")
                    for ((i, word) in words.withIndex()) {
                        HorizontalDivider()
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(word, Modifier.weight(1f), fontWeight = FontWeight.Bold)
                            Text(if (signal.ai.isEmpty()) "暂无逐词反馈" else signal.label(i),
                                style = MaterialTheme.typography.labelMedium)
                        }
                        if (local != null) {
                            val ref = local.optJSONArray("reference")?.optString(i).orEmpty()
                            val heard = local.optJSONArray("observed")?.optString(i).orEmpty()
                            val status = when (signal.local.getOrNull(i)) {
                                '=' -> "吻合"
                                '+' -> "接近"
                                '?' -> "有差异"
                                else -> "无参照"
                            }
                            Text("词典 " + ref.ifBlank { "—" } + "   →   本机 " + heard.ifBlank { "—" } + " · " + status,
                                style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    local?.let { Text("原始音素  " + it.optString("raw"), style = MaterialTheme.typography.bodySmall) }
                    attempt.validReview()?.optString("evidence")?.takeIf { it.isNotBlank() }?.let {
                        Text("AI 听辨  $it", style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (state.installed) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("录完自动初检", Modifier.weight(1f))
                        Switch(checked = state.enabled, onCheckedChange = { LocalPhoneModel.enable(app, it) })
                    }
                }
                if (overview != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = if (state.installed) !overview.advanceAfterSave else stay,
                            onCheckedChange = { if (state.installed) overview.changeAdvance(!it) else stay = it })
                        Text("录完停在本题看结果")
                    }
                }
                Text("首次下载约 71 MB，之后离线识别。只在本机保留音素，不参与评分或盲听上传。",
                    style = MaterialTheme.typography.bodySmall)
                Text("MyWork 同款 · anyspeech/zipa-small-crctc-500k · CC BY 4.0",
                    style = MaterialTheme.typography.labelSmall)
            }
        },
        confirmButton = {
            when {
                state.progress != null && state.progress != 100 ->
                    TextButton(onClick = { LocalPhoneModel.cancel(); pendingCheck = false }) { Text("取消下载") }
                !state.installed && state.progress == null ->
                    TextButton(onClick = {
                        if (overview != null) overview.changeAdvance(!stay)
                        pendingCheck = attempt != null
                        LocalPhoneModel.install(app)
                    }) { Text("下载并开启") }
                canCheck && store != null ->
                    TextButton(onClick = { LocalPhoneModel.analyze(app, store, id) }) { Text("补检本条") }
            }
        },
        dismissButton = { TextButton(onClick = { open = false }) { Text("关闭") } },
    )
}
