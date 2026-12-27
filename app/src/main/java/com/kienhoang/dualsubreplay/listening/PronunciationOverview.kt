package com.kienhoang.dualsubreplay.listening

import android.content.SharedPreferences
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal data class PronunciationOverviewAction(
    val label: String, val enabled: Boolean = true, val run: () -> Unit,
)

internal typealias PronunciationOverviewContent = @Composable (
    List<PronunciationOverviewAction>, Boolean, String, (() -> Unit)?
) -> Unit

internal enum class PronunciationOverviewLayout(val label: String) {
    LIST("列表"), GROUP("分组"), TABLE("表格"), GRID("网格"),
}

internal enum class PronunciationOverviewSort(val label: String) {
    NUMBER("编号"), LOW_SCORE("低分优先"), UNRECORDED("未录优先"),
}

internal enum class PronunciationOverviewFilter(val label: String) {
    ALL("全部"), NEW("未录"), UPLOAD("待上传"), PENDING("待评分"),
    SCORED("已评分"), DONE("已完成"), DEFERRED("已放弃"),
}

internal class PronunciationOverviewState(private val prefs: SharedPreferences) {
    var query by mutableStateOf("")
    var layout by mutableStateOf(PronunciationOverviewLayout.entries.firstOrNull {
        it.name == prefs.getString("overview_layout", null)
    } ?: PronunciationOverviewLayout.LIST)
        private set
    var sort by mutableStateOf(PronunciationOverviewSort.entries.firstOrNull {
        it.name == prefs.getString("overview_sort", null)
    } ?: PronunciationOverviewSort.NUMBER)
        private set
    var filter by mutableStateOf(PronunciationOverviewFilter.ALL)
    fun changeLayout(value: PronunciationOverviewLayout) {
        layout = value
        prefs.edit().putString("overview_layout", value.name).apply()
    }
    fun changeSort(value: PronunciationOverviewSort) {
        sort = value
        prefs.edit().putString("overview_sort", value.name).apply()
    }
}

internal data class PronunciationOverviewRow(
    val key: PronunciationPromptKey, val text: String, val stage: String,
    val score: Int?, val membership: String = "", val hasRecording: Boolean = false,
) {
    val unrecorded: Boolean get() = !hasRecording && membership.isBlank()
    val group: String get() = membership.ifBlank { pronunciationStageLabel(stage) }
}

internal fun filterAndSortOverview(
    rows: List<PronunciationOverviewRow>, query: String, filter: PronunciationOverviewFilter,
    sort: PronunciationOverviewSort,
): List<PronunciationOverviewRow> {
    val q = query.trim().removePrefix("#")
    val byNumber = compareBy<PronunciationOverviewRow> { it.key.expression }.thenBy { it.key.number }
    val order = when (sort) {
        PronunciationOverviewSort.NUMBER -> byNumber
        PronunciationOverviewSort.LOW_SCORE -> compareBy<PronunciationOverviewRow> { it.score ?: 101 }.then(byNumber)
        PronunciationOverviewSort.UNRECORDED -> compareByDescending<PronunciationOverviewRow> { it.unrecorded }.then(byNumber)
    }
    return rows.filter { row ->
        val matching = q.isEmpty() || row.text.contains(q, ignoreCase = true) ||
            row.key.label.equals(q, true) || (row.key.expression && q.startsWith("e", true) &&
                q.drop(1).toIntOrNull() == row.key.number)
        matching && when (filter) {
            PronunciationOverviewFilter.ALL -> true
            PronunciationOverviewFilter.NEW -> row.unrecorded
            PronunciationOverviewFilter.UPLOAD -> row.stage == "recorded"
            PronunciationOverviewFilter.PENDING -> row.stage == "pending"
            PronunciationOverviewFilter.SCORED -> row.score != null
            PronunciationOverviewFilter.DONE -> row.membership == "已完成"
            PronunciationOverviewFilter.DEFERRED -> row.membership == "已放弃"
        }
    }.sortedWith(order)
}

internal fun nextOverviewUnrecorded(rows: List<PronunciationOverviewRow>, anchor: PronunciationPromptKey?): PronunciationPromptKey? {
    val index = rows.indexOfFirst { it.key == anchor }
    return (rows.drop(index + 1) + rows.take(index.coerceAtLeast(0)))
        .firstOrNull { it.unrecorded && it.key != anchor }?.key
}

private data class OverviewLine(
    val id: String, val rows: List<PronunciationOverviewRow> = emptyList(), val title: String? = null,
)

private fun overviewLines(rows: List<PronunciationOverviewRow>, layout: PronunciationOverviewLayout): List<OverviewLine> =
    when (layout) {
        PronunciationOverviewLayout.GROUP -> rows.groupBy { it.group }.flatMap { (title, group) ->
            listOf(OverviewLine("group_" + title, title = "$title · ${group.size}")) +
                group.map { OverviewLine(it.key.label, listOf(it)) }
        }
        PronunciationOverviewLayout.GRID -> rows.chunked(3).map { OverviewLine(it.first().key.label, it) }
        else -> rows.map { OverviewLine(it.key.label, listOf(it)) }
    }

@Composable
internal fun PronunciationOverviewDialog(
    words: PronunciationStore?, expressions: PronunciationStore?, anchor: PronunciationPromptKey?,
    state: PronunciationOverviewState, expressionTools: Boolean, onToolsMode: (Boolean) -> Unit, scrollToAnchor: Boolean,
    actions: List<PronunciationOverviewAction>, busy: Boolean, message: String, onCancel: (() -> Unit)?,
    onSelect: (PronunciationPromptKey) -> Unit, onClose: () -> Unit,
) {
    var wordRoot by remember(words) { mutableStateOf<JSONObject?>(null) }
    var expressionRoot by remember(expressions) { mutableStateOf<JSONObject?>(null) }
    LaunchedEffect(words) { words?.let { store -> store.changes.collect { wordRoot = withContext(Dispatchers.IO) { store.snapshot() } } } }
    LaunchedEffect(expressions) { expressions?.let { store -> store.changes.collect { expressionRoot = withContext(Dispatchers.IO) { store.snapshot() } } } }
    val all = remember(wordRoot, expressionRoot) {
        val wordRows = wordRoot?.let { root -> root.words().map { word ->
            PronunciationOverviewRow(PronunciationPromptKey(false, word.wordId()), word.wordText(),
                root.practiceStage(word), word.wordScore(),
                when { word.completed() -> "已完成"; word.deferred() -> "已放弃"; else -> "" },
                word.attempts().isNotEmpty())
        } }.orEmpty()
        val expressionRows = expressionRoot?.let { root -> root.words().map { prompt ->
            PronunciationOverviewRow(PronunciationPromptKey(true, prompt.wordId()), prompt.wordText(),
                root.practiceStage(prompt), prompt.wordScore(), hasRecording = prompt.attempts().isNotEmpty())
        } }.orEmpty()
        wordRows + expressionRows
    }
    val matches = remember(all, state.query, state.filter, state.sort) {
        filterAndSortOverview(all, state.query, state.filter, state.sort)
    }
    val lines = remember(matches, state.layout) { overviewLines(matches, state.layout) }
    val displayed = remember(lines) { lines.flatMap { it.rows } }
    val next = remember(displayed, anchor) { nextOverviewUnrecorded(displayed, anchor) }
    val listState = rememberLazyListState()
    var anchored by remember(anchor) { mutableStateOf(false) }
    var jumpKey by remember { mutableStateOf<PronunciationPromptKey?>(null) }
    var jumpTop by remember { mutableIntStateOf(0) }
    var consumedTop by remember { mutableIntStateOf(0) }
    var jumpToResults by remember { mutableStateOf(false) }
    fun showResults() { jumpToResults = true; jumpTop++ }
    fun jump(expression: Boolean) {
        state.query = ""
        state.filter = PronunciationOverviewFilter.ALL
        val first = all.filter { it.key.expression == expression }.minByOrNull { it.key.number }
        if (first == null) {
            onToolsMode(expression)
            jumpToResults = false; jumpTop++
        } else jumpKey = first.key
    }
    LaunchedEffect(lines, jumpKey, jumpTop, anchor, state.query, state.filter, state.layout, state.sort) {
        when {
            jumpKey != null -> {
                val index = lines.indexOfFirst { line -> line.rows.any { it.key == jumpKey } }
                if (index >= 0) {
                    listState.scrollToItem(index + 1)
                    jumpKey = null
                    anchored = true
                }
            }
            consumedTop != jumpTop -> {
                listState.scrollToItem(if (jumpToResults && lines.isNotEmpty()) 1 else 0)
                consumedTop = jumpTop; anchored = true
            }
            scrollToAnchor && !anchored && anchor != null -> {
                val index = lines.indexOfFirst { line -> line.rows.any { it.key == anchor } }
                if (index >= 0) { listState.scrollToItem(index + 1); anchored = true }
            }
        }
    }
    Dialog(onDismissRequest = { if (!busy) onClose() },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false, decorFitsSystemWindows = false)) {
        Scaffold(topBar = {
            Column(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("发音总览", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    TextButton(enabled = !busy, onClick = { jumpToResults = false; jumpTop++ }) { Text("管理") }
                    TextButton(enabled = !busy, onClick = onClose, modifier = Modifier.testTag("pronunciation_overview_close")) {
                        Text(if (anchor != null) "返回本题" else "返回")
                    }
                }
                OutlinedTextField(value = state.query, onValueChange = { state.query = it; showResults() },
                    label = { Text("搜索编号或英文") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("pronunciation_overview_search"))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    PronunciationOverviewLayout.entries.forEach { layout ->
                        FilterChip(selected = state.layout == layout, onClick = { state.changeLayout(layout); showResults() },
                            label = { Text(layout.label) }, modifier = Modifier.testTag("pronunciation_layout_" + layout.name))
                    }
                    VerticalDivider(Modifier.height(32.dp).align(Alignment.CenterVertically))
                    PronunciationOverviewSort.entries.forEach { sort ->
                        FilterChip(selected = state.sort == sort, onClick = { state.changeSort(sort); showResults() },
                            label = { Text(sort.label) })
                    }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    PronunciationOverviewFilter.entries.forEach { filter ->
                        FilterChip(selected = state.filter == filter, onClick = { state.filter = filter; showResults() },
                            label = { Text(filter.label) })
                    }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("${matches.size} 条", modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelSmall)
                    TextButton(enabled = !busy, onClick = { jump(false) }, contentPadding = PaddingValues(horizontal = 5.dp)) { Text("到开头") }
                    TextButton(enabled = !busy, onClick = { jump(true) }, contentPadding = PaddingValues(horizontal = 5.dp)) { Text("到表达") }
                    TextButton(enabled = !busy && next != null, onClick = { next?.let(onSelect) },
                        contentPadding = PaddingValues(horizontal = 5.dp), modifier = Modifier.testTag("pronunciation_overview_next_unrecorded")) { Text("下一个未录") }
                }
                if (busy) Row(verticalAlignment = Alignment.CenterVertically) {
                    LinearProgressIndicator(Modifier.weight(1f))
                    if (onCancel != null) TextButton(onClick = onCancel) { Text("停止") }
                }
                if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.labelSmall,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }) { padding ->
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize().testTag("pronunciation_overview").padding(padding)
                .navigationBarsPadding().imePadding().padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                item(key = "tools") {
                    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("管理", modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                            FilterChip(selected = !expressionTools, enabled = !busy, onClick = { onToolsMode(false) },
                                label = { Text("单词 ${all.count { !it.key.expression }}") })
                            FilterChip(selected = expressionTools, enabled = !busy, onClick = { onToolsMode(true) },
                                label = { Text("表达 ${all.count { it.key.expression }}") })
                        }
                        actions.chunked(3).forEach { pair ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                pair.forEach { action ->
                                    OutlinedButton(onClick = action.run, enabled = !busy && action.enabled,
                                        modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp)) {
                                        Text(action.label, maxLines = 2, style = MaterialTheme.typography.labelLarge)
                                    }
                                }
                                repeat(3 - pair.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                        Text(if (expressionTools) "下载新增表达只更新题库；上传录音发送原声；拉取评分下载已完成的分析。"
                            else "上传录音发送原声；拉取评分下载已完成的分析，不补充新词。",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (state.layout == PronunciationOverviewLayout.TABLE) {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("编号", Modifier.width(52.dp), style = MaterialTheme.typography.labelSmall)
                                Text("英文", Modifier.weight(1f), style = MaterialTheme.typography.labelSmall)
                                Text("状态 / 分数", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        HorizontalDivider()
                    }
                }
                items(lines, key = { it.id }) { line ->
                    if (line.title != null) Text(line.title, Modifier.padding(top = 10.dp, bottom = 3.dp),
                        style = MaterialTheme.typography.titleSmall)
                    else if (state.layout == PronunciationOverviewLayout.GRID) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            line.rows.forEach { row ->
                                Surface(shape = RoundedCornerShape(8.dp), color = if (row.key == anchor)
                                    MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                                    modifier = Modifier.weight(1f).height(82.dp).testTag("pronunciation_overview_" + row.key.label)
                                        .clickable(enabled = !busy, role = Role.Button) { onSelect(row.key) }) {
                                    Column(Modifier.padding(5.dp), verticalArrangement = Arrangement.SpaceBetween) {
                                        Text(row.key.label + row.membership.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty(),
                                            style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(row.text, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        PronunciationBadge(row.stage, row.score)
                                    }
                                }
                            }
                            repeat(3 - line.rows.size) { Spacer(Modifier.weight(1f)) }
                        }
                    } else {
                        val row = line.rows.single()
                        val compact = state.layout == PronunciationOverviewLayout.TABLE
                        Surface(shape = RoundedCornerShape(if (compact) 2.dp else 10.dp),
                            color = if (row.key == anchor) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth().testTag("pronunciation_overview_" + row.key.label)
                                .clickable(enabled = !busy, role = Role.Button) { onSelect(row.key) }) {
                            Row(Modifier.heightIn(min = if (compact) 40.dp else 48.dp).padding(horizontal = 8.dp, vertical = if (compact) 4.dp else 8.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(row.key.label, Modifier.width(48.dp), style = MaterialTheme.typography.labelLarge)
                                Column(Modifier.weight(1f)) {
                                    Text(row.text, style = if (compact) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
                                        maxLines = if (compact) 1 else 2, overflow = TextOverflow.Ellipsis)
                                    if (row.membership.isNotBlank()) Text(row.membership, style = MaterialTheme.typography.labelSmall)
                                }
                                PronunciationBadge(row.stage, row.score)
                            }
                        }
                    }
                }
                if (matches.isEmpty()) item { Text("没有匹配的练习。", style = MaterialTheme.typography.bodyMedium) }
            }
        }
    }
}
