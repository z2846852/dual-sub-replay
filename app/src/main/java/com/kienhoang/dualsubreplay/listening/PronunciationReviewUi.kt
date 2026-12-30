package com.kienhoang.dualsubreplay.listening

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Composable
internal fun ReadingModeMenu(shadow: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(enabled = enabled, onClick = { open = true }, modifier = Modifier.testTag("practice_mode")) {
            Text(if (shadow) "跟读" else "朗读", fontWeight = FontWeight.Bold)
            Icon(Icons.Filled.ArrowDropDown, "切换练习方式")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (value in listOf(false, true)) {
                DropdownMenuItem(text = { Text(if (value) "跟读 · 自动播放示范" else "朗读 · 自己先读") },
                    trailingIcon = { if (shadow == value) Text("✓") },
                    onClick = { open = false; change(value) })
            }
        }
    }
}

@Composable
internal fun ReadingHint(text: String, shadow: Boolean, played: Boolean) {
    val cache by PronunciationVoiceCache.state.collectAsState()
    val hint = when {
        played -> "已播放本题示范 · 录音按跟读记录"
        shadow -> "尚未播放示范 · 现在录音按朗读记录"
        else -> "未播放示范 · 录音按朗读记录"
    }
    val info = when {
        text in cache.ready -> "已缓存"
        cache.scanning || text !in cache.all -> ""
        else -> "未缓存"
    }
    Text(listOf(hint, info).filter { it.isNotEmpty() }.joinToString(" · "),
        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun AttemptReviewControls(store: PronunciationStore, attempt: JSONObject, enabled: Boolean) {
    val id = attempt.getString("attempt_id")
    val scope = rememberCoroutineScope()
    var open by remember(id) { mutableStateOf("") }
    var saving by remember(id) { mutableStateOf(false) }
    var failed by remember(id) { mutableStateOf(false) }
    val automatic = attempt.suggestedCause()
    val manual = readingCause(attempt.optString("user_cause"))
    fun save(mode: Boolean?, cause: ReadingCause?) {
        if (saving) return
        open = ""
        saving = true
        failed = false
        scope.launch {
            try { withContext(Dispatchers.IO) { store.setReviewChoices(id, mode, cause) } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { failed = true }
            finally { saving = false }
        }
    }
    val editable = enabled && !saving
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Box {
            TextButton(enabled = editable, contentPadding = PaddingValues(horizontal = 3.dp),
                onClick = { open = "mode" }, modifier = Modifier.testTag("recorded_mode")) {
                Text((if (attempt.has("user_shadow")) "已改 · " else "录音 · ") + attempt.reviewModeLabel())
                Icon(Icons.Filled.ArrowDropDown, "校正录音方式")
            }
            DropdownMenu(expanded = open == "mode", onDismissRequest = { open = "" }) {
                Text("仅在本机校正，不改原始播放记录", Modifier.padding(12.dp), style = MaterialTheme.typography.labelSmall)
                DropdownMenuItem(text = { Text("还原记录 · " + if (attempt.actualShadow()) "跟读" else "朗读") },
                    onClick = { save(null, manual) })
                DropdownMenuItem(text = { Text("这次是朗读") }, onClick = { save(false, manual) })
                DropdownMenuItem(text = { Text("这次是跟读") }, onClick = { save(true, manual) })
            }
        }
        Box(Modifier.weight(1f)) {
            val source = when {
                manual != null -> "我选"
                attempt.validReview()?.has("review_detail") == true -> "AI"
                automatic != null -> "推测"
                else -> "原因"
            }
            TextButton(enabled = editable, contentPadding = PaddingValues(horizontal = 3.dp),
                onClick = { open = "reason" }, modifier = Modifier.testTag("reading_reason")) {
                Text("$source · " + (manual ?: automatic)?.label.orEmpty().ifBlank { "选择读错原因" },
                    modifier = Modifier.weight(1f, fill = false))
                Icon(Icons.Filled.ArrowDropDown, "重选读错原因")
            }
            DropdownMenu(expanded = open == "reason", onDismissRequest = { open = "" }) {
                Text("本机选择优先，保留原始建议", Modifier.padding(12.dp), style = MaterialTheme.typography.labelSmall)
                DropdownMenuItem(text = { Text("恢复自动 · " + (automatic?.label ?: "待分析")) },
                    onClick = { save(attempt.opt("user_shadow") as? Boolean, null) })
                ReadingCause.entries.forEach { cause ->
                    DropdownMenuItem(text = { Text(cause.label) }, trailingIcon = { if (manual == cause) Text("✓") },
                        onClick = { save(attempt.opt("user_shadow") as? Boolean, cause) })
                }
            }
        }
    }
    if (failed) Text("更改保存失败，请重试", color = MaterialTheme.colorScheme.error)
    val planned = attempt.optString("practice_mode")
    val notes = listOfNotNull(
        "选了跟读，录音前未播放整题示范".takeIf { planned == "shadow" && !attempt.actualShadow() },
        "朗读模式下手动听过示范".takeIf { planned == "solo" && attempt.actualShadow() },
        "原记录为${if (attempt.actualShadow()) "跟读" else "朗读"}".takeIf { attempt.has("user_shadow") },
        "自动建议 · ${automatic?.label}".takeIf { manual != null && automatic != null && manual != automatic })
    if (notes.isNotEmpty()) Text(notes.joinToString(" · "), style = MaterialTheme.typography.labelSmall)
}

@Composable
internal fun markedSentence(text: String, marks: String, onLight: Boolean = MaterialTheme.colorScheme.surface.luminance() > .45f) =
    remember(text, marks, onLight) {
        buildAnnotatedString {
            append(text)
            if (!validReadingMarks(text, marks)) return@buildAnnotatedString
            readingToken.findAll(text).forEachIndexed { i, token ->
                val mark = marks[i]
                val color = when (mark) {
                    '=' -> if (onLight) Color(0xFF006343) else Color(0xFF68E6B0)
                    '!' -> if (onLight) Color(0xFFA11133) else Color(0xFFFF8E9B)
                    '?' -> if (onLight) Color(0xFF884400) else Color(0xFFFFCC73)
                    else -> return@forEachIndexed
                }
                addStyle(SpanStyle(color = color,
                    fontWeight = if (mark == '=') FontWeight.Medium else FontWeight.Bold,
                    textDecoration = if (mark == '!') TextDecoration.Underline else null),
                    token.range.first, token.range.last + 1)
            }
        }
    }

@Composable
internal fun SentenceLegend() {
    val light = MaterialTheme.colorScheme.surface.luminance() > .45f
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("● 可辨", color = if (light) Color(0xFF006343) else Color(0xFF68E6B0), style = MaterialTheme.typography.labelSmall)
        Text("● 需重练", color = if (light) Color(0xFFA11133) else Color(0xFFFF8E9B), style = MaterialTheme.typography.labelSmall)
        Text("● 存疑", color = if (light) Color(0xFF884400) else Color(0xFFFFCC73), style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
internal fun ReadingComparisonLine(prompt: JSONObject, retest: Boolean) {
    val pair = remember(prompt, retest) { prompt.compareReadingModes(retest) } ?: return
    Row(Modifier.fillMaxWidth().testTag("reading_mode_comparison"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(if (retest) "最近复测" else "同题最近评分", style = MaterialTheme.typography.labelSmall)
        for ((label, score) in listOf("朗读" to pair.solo, "跟读" to pair.shadow)) {
            val color = scoreColor(score)
            Surface(color = color, contentColor = scoreInk(color),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(6.dp)) {
                Text("$label $score", Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                    style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
            }
        }
    }
}
