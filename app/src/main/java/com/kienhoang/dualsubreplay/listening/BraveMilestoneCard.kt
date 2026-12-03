package com.kienhoang.dualsubreplay.listening

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private const val BRAVE_URL = "https://www.myvocab.info/en"
private fun braveDate(time: Long): String = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
    .withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(time))

@Composable
internal fun BraveMilestoneCard() {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val prefs = remember(context) { context.getSharedPreferences("brave_milestone_v1", Context.MODE_PRIVATE) }
    var records by remember(prefs) { mutableStateOf(BraveRecord.decode(prefs.getString("records", "").orEmpty())) }
    var editing by rememberSaveable { mutableStateOf(false) }
    var showAll by rememberSaveable { mutableStateOf(false) }
    var estimate by rememberSaveable { mutableStateOf("") }
    var lower by rememberSaveable { mutableStateOf("") }
    var upper by rememberSaveable { mutableStateOf("") }
    var reliability by rememberSaveable { mutableStateOf("unknown") }
    var error by rememberSaveable { mutableStateOf("") }
    var deleting by remember { mutableStateOf<BraveRecord?>(null) }
    fun persist(next: List<BraveRecord>): Boolean {
        if (!prefs.edit().putString("records", BraveRecord.encode(next)).commit()) {
            error = "保存失败，原记录未修改"
            return false
        }
        records = next
        error = ""
        return true
    }
    val latest = BraveRecord.latestUsable(records)
    val nextMilestone = latest?.let { BraveRecord.nextMilestone(it.estimate) }
    Card(
        modifier = Modifier.fillMaxWidth().testTag("brave_milestone"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("能力里程碑 · BRAVE", style = MaterialTheme.typography.titleMedium)
            Text("阅读接受性词汇量（词族） · 官方在线测试约 2 分钟 · 成绩手工记录在本机",
                style = MaterialTheme.typography.labelSmall)
            Text(latest?.let { "${it.estimate} 词族" } ?: "尚未测评", style = MaterialTheme.typography.headlineMedium)
            if (latest != null) {
                val previous = records.firstOrNull { it.time < latest.time && it.reliability != "flagged" }
                val change = previous?.let { latest.estimate - it.estimate }
                Text(braveDate(latest.time) + " · " + (change?.let { "较上次 " + (if (it >= 0) "+" else "") + it } ?: "首次记录"),
                    style = MaterialTheme.typography.labelMedium)
                Text(if (latest.lower != null) "95% 区间 ${latest.lower}–${latest.upper}" else "未录入置信区间",
                    style = MaterialTheme.typography.labelSmall)
                Text(if (latest.reliability == "passed") "可靠性：用户记录为通过" else "可靠性：未记录",
                    style = MaterialTheme.typography.labelSmall)
                if (nextMilestone != null) {
                    Text("下一估值里程碑：$nextMilestone 词族")
                    LinearProgressIndicator(progress = { (latest.estimate.toFloat() / nextMilestone).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth())
                }
                Text("估值变化可能来自测量误差，不等于实际新增词数。", style = MaterialTheme.typography.labelSmall)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = {
                    error = ""
                    try { uriHandler.openUri(BRAVE_URL) }
                    catch (_: Exception) { error = "无法打开浏览器，请访问 $BRAVE_URL" }
                }, modifier = Modifier.weight(1f).testTag("brave_open_official")) { Text("官方测评") }
                TextButton(onClick = { editing = true; error = "" }, modifier = Modifier.testTag("brave_add_record")) { Text("录入成绩") }
            }
            if (editing) {
                OutlinedTextField(value = estimate, onValueChange = { estimate = it; error = "" }, label = { Text("估计词族数") },
                    singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = lower, onValueChange = { lower = it; error = "" }, label = { Text("区间下限（可空）") },
                        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f))
                    OutlinedTextField(value = upper, onValueChange = { upper = it; error = "" }, label = { Text("区间上限（可空）") },
                        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f))
                }
                Text("官方可靠性检查（按结果填写）", style = MaterialTheme.typography.labelSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("unknown" to "未记录", "passed" to "通过", "flagged" to "存疑").forEach { (key, label) ->
                        FilterChip(selected = reliability == key, onClick = { reliability = key }, label = { Text(label) })
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        val record = BraveRecord.parse(System.currentTimeMillis(), estimate, lower, upper, reliability)
                        if (record == null) error = "请输入 0–28276 的整数词族数；区间须同时填写且包含估值。"
                        else if (persist(listOf(record) + records)) {
                            editing = false; estimate = ""; lower = ""; upper = ""; reliability = "unknown"
                        }
                    }, modifier = Modifier.testTag("brave_save")) { Text("保存本地") }
                    TextButton(onClick = { editing = false; error = "" }) { Text("取消") }
                }
            }
            if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
            if (records.isNotEmpty()) {
                Text("测评历史 · ${records.size} 次", style = MaterialTheme.typography.titleSmall)
                (if (showAll) records else records.take(5)).forEach { record ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("${record.estimate} 词族 · ${braveDate(record.time)}", style = MaterialTheme.typography.bodyMedium)
                            Text((if (record.lower != null) "${record.lower}–${record.upper} · " else "") +
                                when (record.reliability) { "passed" -> "通过"; "flagged" -> "存疑 · 不计入里程碑"; else -> "可靠性未知" },
                                style = MaterialTheme.typography.labelSmall)
                        }
                        TextButton(onClick = { deleting = record }) { Text("删除") }
                    }
                }
                if (records.size > 5) TextButton(onClick = { showAll = !showAll }) { Text(if (showAll) "收起历史" else "全部历史") }
            }
            Text("当前使用原站测评，需联网；未集成官方离线题库，记录不会自动上传或同步。",
                style = MaterialTheme.typography.labelSmall)
        }
    }
    deleting?.let { record ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text("删除本次成绩？") },
            text = { Text("${record.estimate} 词族 · ${braveDate(record.time)}") },
            confirmButton = { TextButton(onClick = { if (persist(records - record)) deleting = null }) { Text("删除") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } })
    }
}
