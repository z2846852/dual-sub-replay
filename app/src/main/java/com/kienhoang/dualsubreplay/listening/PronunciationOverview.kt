package com.kienhoang.dualsubreplay.listening

import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Checked settings are edited in place; ordinary actions leave the management panel. */
internal data class PronunciationOverviewAction(
    val label: String, val enabled: Boolean = true,
    val checked: Boolean? = null, val testTag: String? = null, val run: () -> Unit,
)
internal typealias PronunciationOverviewContent = @Composable (
    List<PronunciationOverviewAction>, Boolean, String, (() -> Unit)?
) -> Unit

internal enum class PronunciationOverviewLayout(val label: String) { LIST("列表"), GROUP("分组"), TABLE("表格"), GRID("网格") }
internal enum class OverviewCorpus(val label: String) { ALL("词句混练"), WORDS("单词"), EXPRESSIONS("短句 / 短语") }
internal enum class OverviewVoice(val label: String, val reference: Boolean?) {
    INHERIT("沿用旧设置", null), SOLO("朗读", false), SHADOW("跟读", true)
}

private inline fun <reified T : Enum<T>> SharedPreferences.enum(key: String, fallback: T): T =
    enumValues<T>().firstOrNull { it.name == getString(key, null) } ?: fallback

/** File holds display preferences only. No recording, queue membership or score is changed here. */
internal class PronunciationOverviewState(private val prefs: SharedPreferences) {
    var query by mutableStateOf("")
    var causeFilter by mutableStateOf("")
    var modeFilter by mutableStateOf("")
    var searchOpen by mutableStateOf(false)
    var managementOpen by mutableStateOf(false)
    var viewport: OverviewViewport? = null
    var layout by mutableStateOf(prefs.enum("overview_layout", PronunciationOverviewLayout.GRID))
        private set
    var sort by mutableStateOf(prefs.enum("overview_sort", PronunciationOverviewSort.MIXED))
        private set
    var options by mutableStateOf(PronunciationQueueOptions(
        excludeCompleted = prefs.getBoolean("overview_exclude_completed", true),
        excludeDeferred = prefs.getBoolean("overview_exclude_deferred", true),
        queues = PronunciationWorkQueue.entries.filter { it.name in prefs.getStringSet("overview_queues", emptySet()).orEmpty() }.toSet(),
    ))
        private set
    var corpus by mutableStateOf(prefs.enum("overview_corpus", OverviewCorpus.ALL))
        private set
    var voice by mutableStateOf(prefs.enum("overview_voice", OverviewVoice.INHERIT))
        private set
    var shuffle by mutableStateOf(prefs.getBoolean("overview_shuffle", false))
        private set
    var advanceAfterSave by mutableStateOf(prefs.getBoolean("overview_advance", true))
        private set
    fun changeOptions(value: PronunciationQueueOptions) {
        options = value
        prefs.edit().putBoolean("overview_exclude_completed", value.excludeCompleted)
            .putBoolean("overview_exclude_deferred", value.excludeDeferred)
            .putStringSet("overview_queues", value.queues.map { it.name }.toSet()).apply()
    }
    fun changeLayout(value: PronunciationOverviewLayout) { layout = value; prefs.edit().putString("overview_layout", value.name).apply() }
    fun changeSort(value: PronunciationOverviewSort) { sort = value; prefs.edit().putString("overview_sort", value.name).apply() }
    fun changeCorpus(value: OverviewCorpus) { corpus = value; prefs.edit().putString("overview_corpus", value.name).apply() }
    fun changeVoice(value: OverviewVoice) { voice = value; prefs.edit().putString("overview_voice", value.name).apply() }
    fun changeShuffle(value: Boolean) { shuffle = value; prefs.edit().putBoolean("overview_shuffle", value).apply() }
    fun changeAdvance(value: Boolean) { advanceAfterSave = value; prefs.edit().putBoolean("overview_advance", value).apply() }
}

private data class OverviewLoad(val rows: List<PronunciationOverviewRow> = emptyList(), val inventory: TransferInventory = TransferInventory(),
    val ready: Boolean = false, val failed: Boolean = false)

@Composable
private fun overviewRows(store: PronunciationStore?, expression: Boolean, retry: Int): OverviewLoad {
    var result by remember(store) { mutableStateOf(OverviewLoad()) }
    LaunchedEffect(store, retry) {
        store?.changes?.collect {
            try {
                result = withContext(Dispatchers.IO) {
                    val snapshot = store.snapshot()
                    OverviewLoad(snapshot.pronunciationOverviewRows(expression), snapshot.transferInventory(expression), ready = true)
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { result = result.copy(failed = true) }
        }
    }
    return result
}

@Composable
internal fun PronunciationOverviewDialog(
    words: PronunciationStore?, expressions: PronunciationStore?, anchor: PronunciationPromptKey?,
    state: PronunciationOverviewState, expressionTools: Boolean, onToolsMode: (Boolean) -> Unit, scrollToAnchor: Boolean,
    actions: List<PronunciationOverviewAction>, busy: Boolean, message: String, onCancel: (() -> Unit)?,
    onSelect: (PronunciationPromptKey) -> Unit, onClose: () -> Unit,
    onPractice: ((List<PronunciationOverviewRow>, PronunciationPromptKey, Boolean?) -> Unit)? = null,
) {
    var retry by remember { mutableIntStateOf(0) }
    val wordLoad = overviewRows(words, false, retry)
    val expressionLoad = overviewRows(expressions, true, retry)
    val transfers = rememberPracticeTransfers()
    val blocked = busy || transfers.running
    val cancelTransfer: (() -> Unit)? = if (transfers.running) transfers::cancel else onCancel
    val statusText = transfers.progress.ifBlank { message }
    val stores = listOfNotNull(words?.takeIf { wordLoad.ready && !wordLoad.failed },
        expressions?.takeIf { expressionLoad.ready && !expressionLoad.failed })
    val scoreStores = stores.filter {
        if (it.expressionMode) expressionLoad.inventory.hasUploads else wordLoad.inventory.hasUploads
    }
    val pending = remember(wordLoad, expressionLoad) {
        (wordLoad.inventory.takes.filterNot { wordLoad.failed } +
            expressionLoad.inventory.takes.filterNot { expressionLoad.failed }).sortedByDescending { it.created }
    }
    val awaiting = wordLoad.inventory.awaiting + expressionLoad.inventory.awaiting
    val stillLoading = (words != null && !wordLoad.ready && !wordLoad.failed) ||
        (expressions != null && !expressionLoad.ready && !expressionLoad.failed)
    var review by remember { mutableStateOf<List<ReviewTake>?>(null) }
    review?.let { snapshot ->
        // Never add an unreviewed attempt after the dialog opens. A deleted draft disappears immediately.
        val live = remember(pending, snapshot) { snapshot.intersect(pending.toSet()).toList() }
        RecordingReview(live, stores, { review = null }) { approved ->
            review = null
            transfers.run(stores, approved)
        }
    }
    if (transfers.report.isNotBlank()) AlertDialog(onDismissRequest = transfers::dismissReport,
        title = { Text("处理结果") },
        text = { Text(transfers.report, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton(onClick = transfers::dismissReport) { Text("完成") } })
    val all = remember(wordLoad, expressionLoad) { wordLoad.rows + expressionLoad.rows }
    val scoped = remember(all, state.corpus) { when (state.corpus) {
        OverviewCorpus.ALL -> all
        OverviewCorpus.WORDS -> wordLoad.rows
        OverviewCorpus.EXPRESSIONS -> expressionLoad.rows
    } }
    val options = state.options
    val queried = remember(scoped, state.query, state.sort, state.causeFilter, state.modeFilter) {
        // Interleave only after applying search, membership and queue filters.
        val sort = if (state.sort == PronunciationOverviewSort.MIXED) PronunciationOverviewSort.NUMBER else state.sort
        val filtered = scoped.filter { row ->
            (state.modeFilter.isEmpty() || row.recordedMode == state.modeFilter) &&
                (state.causeFilter.isEmpty() || row.cause == state.causeFilter)
        }
        filterAndSortOverview(filtered, state.query, PronunciationQueueOptions(excludeCompleted = false, excludeDeferred = false), sort)
    }
    val base = remember(queried, options.excludeCompleted, options.excludeDeferred) {
        val exclusions = options.copy(queues = emptySet())
        queried.filter { it.matches(exclusions) }
    }
    val hiddenWork = remember(queried, options) {
        hiddenPronunciationWork(queried, options).groupingBy { it.membership }.eachCount().entries
            .joinToString("、") { (group, count) -> "${group} ${count} 条" }
    }
    val counts = remember(base) { PronunciationWorkQueue.entries.associateWith { queue -> base.count { it.matchesQueue(queue) } } }
    val matches = remember(base, options.queues, state.sort) {
        val visible = if (options.queues.isEmpty()) base else base.filter { row -> options.queues.any { row.matchesQueue(it) } }
        if (state.sort == PronunciationOverviewSort.MIXED) weavePrompts(visible) else visible
    }
    var practiceOptions by remember { mutableStateOf(false) }
    var requestSearchFocus by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Dialog(onDismissRequest = { if (!blocked) onClose() },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false, decorFitsSystemWindows = false)) {
        val focus = LocalFocusManager.current
        val keyboard = LocalSoftwareKeyboardController.current
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal = 12.dp)) {
                val density = LocalDensity.current
                val compact = maxHeight < 620.dp || density.fontScale > 1.25f || state.searchOpen
                val columns = overviewGridColumns(maxWidth, density.fontScale)
                val lines = remember(matches, state.layout, columns) { overviewLines(matches, state.layout, columns) }
                val displayed = remember(lines) { lines.flatMap { it.rows } }
                val next = remember(displayed, anchor) { nextOverviewUnrecorded(displayed, anchor) }
                val listState = rememberLazyListState()
                val prefix = if (compact) 1 else 0
                var restored by remember { mutableStateOf(false) }
                fun rememberPlace() {
                    val index = listState.firstVisibleItemIndex - prefix
                    // Negative index means the compact filter block is still the top visible item.
                    state.viewport = OverviewViewport(lines.getOrNull(index)?.id, index, listState.firstVisibleItemScrollOffset)
                }
                fun toTop() {
                    state.viewport = null; restored = true
                    scope.launch { listState.scrollToItem(0) }
                }
                fun goTo(key: PronunciationPromptKey) {
                    val index = lines.indexOfFirst { line -> line.rows.any { it.key == key } }
                    if (index >= 0) { restored = true; focus.clearFocus(); keyboard?.hide(); scope.launch { listState.scrollToItem(index + prefix) } }
                }
                fun startAt(picked: PronunciationPromptKey? = null) {
                    if (blocked || displayed.isEmpty()) return
                    rememberPlace(); focus.clearFocus(); keyboard?.hide()
                    val sequence = overviewSessionOrder(displayed, state.shuffle, displayed.firstOrNull { it.key == picked })
                    val first = picked ?: sequence.first().key
                    if (onPractice == null) onSelect(first) else onPractice(sequence, first, state.voice.reference)
                }
                val loading = (words != null && !wordLoad.ready && !wordLoad.failed) ||
                    (expressions != null && !expressionLoad.ready && !expressionLoad.failed) || (words == null && expressions == null)
                // A store initially emits an empty/loading frame when returning from the focus screen.
                // Wait for the stores before choosing the nearest surviving item rather than losing the saved offset.
                LaunchedEffect(lines, loading, anchor, compact) {
                    if (restored || loading || lines.isEmpty()) return@LaunchedEffect
                    val saved = state.viewport
                    if (saved != null) {
                        restoreOverviewIndex(saved, lines.map { it.id }, prefix)?.let { idx -> listState.scrollToItem(idx, saved.offset) }
                    } else if (scrollToAnchor && anchor != null) {
                        val idx = lines.indexOfFirst { line -> line.rows.any { it.key == anchor } }
                        if (idx >= 0) listState.scrollToItem(idx + prefix)
                    }
                    restored = true
                }
                val filterControls: @Composable () -> Unit = {
                    Column {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(enabled = !blocked && !stillLoading && pending.isNotEmpty(), onClick = {
                                focus.clearFocus(); keyboard?.hide(); review = pending
                            }, modifier = Modifier.weight(1f).testTag("pronunciation_upload_all"),
                                contentPadding = PaddingValues(horizontal = 6.dp)) { Text("上传录音 ${pending.size}") }
                            OutlinedButton(enabled = !blocked && !stillLoading && scoreStores.isNotEmpty(), onClick = {
                                transfers.run(scoreStores)
                            }, modifier = Modifier.weight(1f).testTag("pronunciation_pull_all"),
                                contentPadding = PaddingValues(horizontal = 6.dp)) {
                                Text(if (awaiting > 0) "拉取评分 · 待评 $awaiting" else "拉取评分")
                            }
                        }
                        if (expressionLoad.ready && !expressionLoad.failed && expressionLoad.rows.isEmpty() && expressions != null) {
                            TextButton(enabled = !blocked, onClick = { transfers.run(listOf(expressions), catalog = true) }) {
                                Text("下载短句和短语，加入混练")
                            }
                        }
                        PracticeVoiceCacheBar(compact = true, refreshKey = all.size)
                        PhoneReview(null, "", null, state, !blocked)
                        if (state.modeFilter.isNotEmpty() || state.causeFilter.isNotEmpty()) {
                            TextButton(onClick = { state.modeFilter = ""; state.causeFilter = ""; toTop() }) {
                                Text(listOf(state.modeFilter, state.causeFilter, "清除 ×").filter { it.isNotEmpty() }.joinToString(" · "))
                            }
                        }
                        OverviewFilters(state, counts, ::toTop)
                        if (hiddenWork.isNotEmpty()) Text("另有待处理录音（$hiddenWork）；取消相应排除即可查看。",
                            modifier = Modifier.padding(vertical = 2.dp).testTag("pronunciation_hidden_work"),
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween) {
                            OverviewMenuButton("${state.corpus.label} · " + (if (state.shuffle) "打乱" else "顺序"),
                                "pronunciation_overview_practice_options", Modifier.weight(1f)) { practiceOptions = true }
                            OverviewViewMenu(state, Modifier.weight(1f), ::toTop)
                        }
                    }
                }
                Column(Modifier.fillMaxSize()) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
                            Text("发音消消乐", style = MaterialTheme.typography.titleLarge, maxLines = 1)
                            Text("显示 ${matches.size} / 共 ${all.size}", modifier = Modifier.testTag("pronunciation_overview_count"),
                                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (compact && listState.firstVisibleItemIndex > 0) TextButton(onClick = ::toTop,
                            contentPadding = PaddingValues(horizontal = 3.dp)) { Text("筛选") }
                        IconButton(onClick = { requestSearchFocus = true; state.searchOpen = true },
                            modifier = Modifier.testTag("pronunciation_overview_open_search")) { Icon(Icons.Filled.Search, "搜索编号或英文") }
                        TextButton(onClick = { rememberPlace(); state.managementOpen = true }, enabled = !blocked,
                            contentPadding = PaddingValues(horizontal = 4.dp), modifier = Modifier.testTag("pronunciation_overview_manage")) { Text("管理") }
                        TextButton(onClick = onClose, enabled = !blocked, contentPadding = PaddingValues(horizontal = 4.dp),
                            modifier = Modifier.testTag("pronunciation_overview_close")) { Text("返回") }
                    }
                    if (state.searchOpen || state.query.isNotEmpty()) {
                        val requester = remember { FocusRequester() }
                        OutlinedTextField(value = state.query, onValueChange = { state.query = it; toTop() }, singleLine = true,
                            placeholder = { Text("搜英文或编号，如 E12", maxLines = 1) },
                            trailingIcon = {
                                TextButton(onClick = {
                                    state.query = ""; state.searchOpen = false; requestSearchFocus = false
                                    focus.clearFocus(); keyboard?.hide(); toTop()
                                }) { Text("取消") }
                            }, modifier = Modifier.fillMaxWidth().focusRequester(requester).testTag("pronunciation_overview_search"))
                        LaunchedEffect(requestSearchFocus) { if (requestSearchFocus) { requester.requestFocus(); requestSearchFocus = false } }
                    }
                    if (!compact) filterControls()
                    if (blocked) Row(verticalAlignment = Alignment.CenterVertically) {
                        LinearProgressIndicator(Modifier.weight(1f))
                        if (cancelTransfer != null) TextButton(onClick = cancelTransfer) { Text("停止") }
                    }
                    if (statusText.isNotBlank()) Text(statusText, style = MaterialTheme.typography.labelSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (wordLoad.failed || expressionLoad.failed) Row(verticalAlignment = Alignment.CenterVertically) {
                        val names = listOfNotNull("单词".takeIf { wordLoad.failed }, "表达".takeIf { expressionLoad.failed })
                        Text(names.joinToString("、") + "读取失败；原记录保留", Modifier.weight(1f),
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = { retry++ }) { Text("重试") }
                    }
                    if (state.layout == PronunciationOverviewLayout.TABLE && !compact) OverviewTableHead()
                    LazyColumn(state = listState, modifier = Modifier.fillMaxWidth().weight(1f).testTag("pronunciation_overview"),
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (compact) item(key = "filters") { Column {
                            filterControls(); if (state.layout == PronunciationOverviewLayout.TABLE) OverviewTableHead()
                        } }
                        items(lines, key = { it.id }) { line ->
                            OverviewResultLine(line, state.layout, columns, anchor, !blocked) { startAt(it) }
                        }
                        if (matches.isEmpty()) item(key = "empty") {
                            Column(Modifier.fillMaxWidth().padding(vertical = 20.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                val title = when {
                                    loading -> "正在读取本机题库…"
                                    state.query.isNotBlank() -> "当前范围没有匹配「${state.query.trim()}」的题。"
                                    options.queues.isNotEmpty() -> "当前范围没有这些练习状态。"
                                    state.modeFilter.isNotEmpty() || state.causeFilter.isNotEmpty() -> "没有符合录音方式和原因筛选的题目。"
                                    scoped.isEmpty() -> "本机还没有这类题。"
                                    else -> "这组题都被排除了。"
                                }
                                Text(title, style = MaterialTheme.typography.titleSmall)
                                when {
                                    loading -> Unit
                                    state.query.isNotBlank() -> TextButton(onClick = { state.query = ""; toTop() },
                                        modifier = Modifier.testTag("pronunciation_overview_clear_query")) { Text("清除搜索，保留筛选") }
                                    options.queues.isNotEmpty() -> TextButton(onClick = {
                                        state.changeOptions(options.copy(queues = emptySet())); toTop()
                                    }, modifier = Modifier.testTag("pronunciation_overview_clear_queues")) { Text("查看所有练习状态") }
                                    state.modeFilter.isNotEmpty() || state.causeFilter.isNotEmpty() ->
                                        TextButton(onClick = { state.modeFilter = ""; state.causeFilter = ""; toTop() }) { Text("清除录音筛选") }
                                    scoped.isEmpty() && state.corpus == OverviewCorpus.EXPRESSIONS ->
                                        TextButton(onClick = { state.managementOpen = true; onToolsMode(true) }) { Text("管理表达题库") }
                                    scoped.isNotEmpty() -> Text("想翻以前的练习，可以取消上方对应的排除项。",
                                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                    HorizontalDivider()
                    OverviewJumpBar(enabled = !blocked && displayed.isNotEmpty(),
                        expression = displayed.any { it.key.expression }, hasNext = next != null,
                        jumpWord = { displayed.firstOrNull()?.let { goTo(it.key) } },
                        jumpExpression = { displayed.firstOrNull { it.key.expression }?.let { goTo(it.key) } },
                        openNext = { next?.let { startAt(it) } }, start = { startAt() })
                }
                if (state.managementOpen) OverviewManagementSheet(expressionTools, onToolsMode,
                    wordLoad.rows.size, expressionLoad.rows.size, actions, blocked) { state.managementOpen = false }
                if (practiceOptions) OverviewPracticeSheet(state, ::toTop) { practiceOptions = false }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OverviewJumpBar(enabled: Boolean, expression: Boolean, hasNext: Boolean, jumpWord: () -> Unit,
    jumpExpression: () -> Unit, openNext: () -> Unit, start: () -> Unit) {
    FlowRow(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.Center, horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(enabled = enabled, onClick = jumpWord, contentPadding = PaddingValues(horizontal = 4.dp)) { Text("到开头") }
        TextButton(enabled = enabled && expression, onClick = jumpExpression, contentPadding = PaddingValues(horizontal = 4.dp)) { Text("到表达") }
        TextButton(enabled = enabled && hasNext, onClick = openNext, contentPadding = PaddingValues(horizontal = 4.dp),
            modifier = Modifier.testTag("pronunciation_overview_next_unrecorded")) { Text("下一个未录") }
        Button(enabled = enabled, onClick = start, contentPadding = PaddingValues(horizontal = 12.dp),
            modifier = Modifier.testTag("pronunciation_overview_start")) { Text("开始练习") }
    }
}
