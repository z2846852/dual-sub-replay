package com.kienhoang.dualsubreplay.listening

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

@Composable
internal fun VoiceGapControl(gap: Long, save: (Long) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { open = true }, modifier = Modifier.testTag("cache_speed")) {
        Text("间隔 ${voiceGapLabel(gap)} ▾")
    }
    if (!open) return
    var input by rememberSaveable(gap) { mutableStateOf(gap.toString()) }
    val value = input.toLongOrNull()?.takeIf { it in voiceGapRange }
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text("Google 语音缓存速度") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("0 ms 表示上一条完成就开始下一条。仍逐条下载，遇到服务端限流会暂停。词句和听力共用，立即生效。")
                listOf(0L, 100L, 200L, 500L, 1000L, 2000L, 5000L, 10000L, 30000L).chunked(3).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        row.forEach { ms ->
                            FilterChip(selected = value == ms, onClick = { input = ms.toString() },
                                label = { Text(voiceGapLabel(ms)) })
                        }
                    }
                }
                OutlinedTextField(
                    value = input, onValueChange = { if (it.length <= 5 && it.all(Char::isDigit)) input = it },
                    label = { Text("自定义间隔（0–60000 毫秒）") },
                    singleLine = true, isError = value == null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.testTag("cache_gap_ms"),
                )
                Text("上次处理含请求和本机保存耗时。若出现 HTTP 429，建议加长间隔，倒计时结束后重试缺失项。",
                    style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(enabled = value != null, onClick = { value?.let(save); open = false },
                modifier = Modifier.testTag("apply_cache_gap")) { Text("应用") }
        },
        dismissButton = { TextButton(onClick = { open = false }) { Text("取消") } },
    )
}
