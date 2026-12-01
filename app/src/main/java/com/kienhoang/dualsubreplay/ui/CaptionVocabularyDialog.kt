package com.kienhoang.dualsubreplay.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.kienhoang.dualsubreplay.data.VideoComprehension
import com.kienhoang.dualsubreplay.listening.ListeningStore
import com.kienhoang.dualsubreplay.listening.PracticalSnapshot
import com.kienhoang.dualsubreplay.listening.captionRawContains
import com.kienhoang.dualsubreplay.listening.captionVocabularyMatches
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Reuse the app's single ListeningStore instance; never open a competing writable store. */
internal val LocalCaptionVocabularyStore = staticCompositionLocalOf<ListeningStore?> { null }

@Composable
internal fun CaptionVocabularyDialog(
    tools: StudyTools,
    comprehension: VideoComprehension,
    onDismiss: () -> Unit,
) {
    val store = LocalCaptionVocabularyStore.current
    val revision = if (store != null) store.state.collectAsState().value.recallRevision else null
    val practical by produceState<PracticalSnapshot?>(null, store, revision) {
        value = store?.let { withContext(Dispatchers.IO) { it.practicalSnapshot() } }
    }
    var selected by remember { mutableStateOf<String?>(null) }
    var filter by remember { mutableStateOf("陌生") }
    var allHistory by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var limit by remember(filter, allHistory, query) { mutableStateOf(40) }
    var confirming by remember { mutableStateOf(false) }
    val counts = tools.captionWordCounts
    val candidates = remember(counts, tools.known, tools.learning, tools.seen, allHistory, filter, query) {
        val keys = if (allHistory) counts.keys + tools.known + tools.learning + tools.seen.keys else counts.keys
        keys.asSequence().filter { key ->
            key.contains(query.trim(), ignoreCase = true) && when (filter) {
                "陌生" -> key !in tools.known && key !in tools.learning
                "已标记" -> key in tools.known
                "已收藏" -> key in tools.learning
                else -> true
            }
        }.sortedWith(compareByDescending<String> { counts[it] ?: 0 }
            .thenByDescending { tools.seen[it] ?: 0 }.thenBy { it }).toList()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { DialogTitle("字幕词汇与学习证据", onClose = onDismiss) },
        text = {
            Column(
                Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val word = selected
                if (word == null) {
                    Text("旧认识标记覆盖率：${comprehension.percent}%", style = MaterialTheme.typography.titleMedium)
                    Text("字幕词次 ${comprehension.words} · 已标记 ${comprehension.known} · 收藏未标记 ${comprehension.learning}")
                    Text("当前字幕范围：${counts.size} 个不同词形 · 陌生词 ${comprehension.newWords.size}")
                    Text("覆盖率包含历史自动标记，不能代表真实听懂率。", style = MaterialTheme.typography.bodySmall)
                    Text(when {
                        tools.spokenLanguageHint == null -> "原声语言未知 · 仅字幕阅读，不自动累计接触"
                        captionAudioMatches(tools.language, tools.spokenLanguageHint) -> "字幕与推断原声语言一致 · 接触不等于听懂"
                        else -> "字幕与推断原声语言不同 · 仅字幕阅读，不自动累计接触"
                    }, style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(!allHistory, { allHistory = false }, { Text("当前字幕") })
                        FilterChip(allHistory, { allHistory = true }, { Text("历史词库") })
                    }
                    OutlinedTextField(query, { query = it }, singleLine = true,
                        label = { Text("搜索词汇") }, modifier = Modifier.fillMaxWidth().testTag("caption_vocab_search"))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("陌生", "已标记", "已收藏", "全部").forEach { choice ->
                            FilterChip(filter == choice, { filter = choice }, { Text(choice) })
                        }
                    }
                    Text("匹配 ${candidates.size} 项 · 按当前字幕出现次数排序")
                    candidates.take(limit).forEach { key ->
                        Row(
                            Modifier.fillMaxWidth().clickable { selected = key }.testTag("caption_vocab_word_$key"),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(key, modifier = Modifier.weight(1f))
                            Text("字幕 ${counts[key] ?: 0} 次  ›", style = MaterialTheme.typography.bodySmall)
                        }
                        HorizontalDivider()
                    }
                    if (candidates.size > limit) TextButton(onClick = { limit += 40 }) { Text("显示更多") }
                    if (confirming) Text("确定将当前字幕的陌生词全部标为认识？这不会增加任何听力或口语训练证据。")
                } else {
                    TextButton(onClick = { selected = null }) { Text("返回词汇统计") }
                    Text(word, style = MaterialTheme.typography.headlineSmall)
                    Text("当前字幕出现：${counts[word] ?: 0} 次")
                    Text("旧认识标记：${if (word in tools.known) "已标记（来源可能为自动或手动）" else "未标记"}")
                    Text("旧自动计数：${tools.seen[word]?.toString() ?: "无保留计数"}")
                    Text("旧计数达到阈值或手动改标后会被清除，不能还原累计接触次数。", style = MaterialTheme.typography.bodySmall)
                    if (word in tools.learning) Text("已收藏")
                    TextButton(onClick = { tools.setKnown("en", word, word !in tools.known) }) {
                        Text(if (word in tools.known) "取消认识标记" else "标为认识")
                    }
                    HorizontalDivider()
                    val snapshot = practical
                    if (snapshot == null) {
                        Text(if (store == null) "未连接训练记录" else "读取训练记录中")
                    } else {
                        val entries = remember(snapshot, word) { captionVocabularyMatches(snapshot, word) }
                        if (entries.isEmpty()) Text("暂无关联词义或专项训练记录")
                        entries.forEach { entry ->
                            Text(entry.meaning.ifBlank { "词义待整理" }, style = MaterialTheme.typography.titleMedium)
                            if (entry.example.isNotBlank()) Text(entry.example)
                            listOf("meaning" to "词义理解", "audio" to "听音识别", "active" to "主动提取").forEach { (mode, label) ->
                                val status = snapshot.state(entry.id, mode)
                                Text("$label：${when {
                                    status == null -> "暂无证据"
                                    status.passed -> "最近练习通过"
                                    else -> "最近练习未通过或仅迁移记录"
                                }}")
                            }
                        }
                        val rawMatches = remember(snapshot, word) {
                            snapshot.raw.filter { captionRawContains(it.optString("text"), word) }
                        }
                        Text("自由口语原文中出现：${rawMatches.size} 篇")
                        Text("其中已审核：${rawMatches.count { snapshot.feedbackFor(it) != null }} 篇")
                        Text("原文出现不等于正确或自发使用；未出现也不代表不会。", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = {
            if (selected == null && comprehension.newWords.isNotEmpty()) {
                TextButton(onClick = {
                    if (confirming) {
                        tools.markAllNewKnown()
                        confirming = false
                    } else confirming = true
                }, modifier = Modifier.testTag(if (confirming) "confirm_mark_all_known" else "mark_all_known")) {
                    Text(if (confirming) "确认全部标记" else "全部标为认识")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = {
                if (confirming) confirming = false else if (selected != null) selected = null else onDismiss()
            }) { Text(if (confirming) "取消" else if (selected != null) "返回" else "关闭") }
        },
    )
}
