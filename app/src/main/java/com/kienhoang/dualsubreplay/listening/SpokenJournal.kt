package com.kienhoang.dualsubreplay.listening

import android.content.Context
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.VerticalAlignBottom
import androidx.compose.material.icons.filled.VerticalAlignTop
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import com.kienhoang.dualsubreplay.assistant.AiSpanStyle
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import android.annotation.SuppressLint
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.viewinterop.AndroidView
import com.z2846852.mykit.FourQuadrantCalendar
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.animateColorAsState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.time.*
import java.util.UUID



private val tones = linkedMapOf("r" to Color(0xFFE34C57), "y" to Color(0xFFE9AD18),
    "b" to Color(0xFF3785EB), "g" to Color(0xFF23AC79))

private fun parseJournal(raw: String, day: String): JSONObject = JSONObject(raw).also { doc ->
    check(doc.getString("date") == day)
    doc.getString("summary")
    doc.getString("retelling")
    doc.getJSONArray("words").strings()
    doc.getJSONArray("phrases").strings()
    val rows = doc.getJSONArray("sentences").rows()
    check(rows.isNotEmpty() && rows.map { it.getString("id") }.distinct().size == rows.size)
    rows.forEach { row ->
        val en = row.getString("en")
        row.getString("zh")
        row.getJSONArray("ai").strings()
        val marks = row.getJSONArray("marks")
        repeat(marks.length()) {
            val m = marks.getJSONArray(it)
            check(m.getInt(0) in 0 until m.getInt(1) && m.getInt(1) <= en.length && m.getString(2) in tones)
        }
    }
}

private object JournalQueue {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    val revision = MutableStateFlow(0L)
    fun prefs(c: Context) = c.getSharedPreferences("spoken_journal_v1", Context.MODE_PRIVATE)
    fun save(c: Context, git: ListeningGitHub?, day: String, sid: String, text: String, done: (Boolean) -> Unit) {
        scope.launch {
            val id = UUID.randomUUID().toString()
            val raw = JSONObject().put("id", id).put("date", day).put("sentenceId", sid)
                .put("createdAt", Instant.now().toString()).put("raw", text).toString()
            val ok = runCatching {
                prefs(c).edit().putString("note:$id", raw).putBoolean("pending:$id", true).commit()
            }.getOrDefault(false)
            withContext(Dispatchers.Main) { revision.value++; done(ok) }
            if (ok) flush(c, git)
        }
    }
    fun flush(c: Context, git: ListeningGitHub?) {
        if (git == null || !git.connected) return
        scope.launch {
            lock.withLock {
                val p = prefs(c)
                for (key in p.all.keys.filter { it.startsWith("pending:") }) {
                    val id = key.substringAfter(':')
                    runCatching {
                        val raw = requireNotNull(p.getString("note:$id", null))
                        git.journalAppend(LocalDate.parse(JSONObject(raw).getString("date")), UUID.fromString(id), raw)
                        p.edit().remove(key).commit()
                        withContext(Dispatchers.Main) { revision.value++ }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SpokenJournalHome(context: Context, store: ListeningStore?, generation: Int) {
    val git = remember(store) { store?.let { ListeningGitHub(context, it) } }
    val revision by JournalQueue.revision.collectAsState()
    val prefs = remember { JournalQueue.prefs(context) }
    val pending = remember(revision, generation) { prefs.all.keys.count { it.startsWith("pending:") } }
    var open by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(git, generation) { JournalQueue.flush(context, git) }
    OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth().testTag("spoken_diary_open"),
        shape = RoundedCornerShape(16.dp), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)) {
        Column(Modifier.weight(1f)) {
            Text("口述日记", style = MaterialTheme.typography.titleMedium)
            Text(if (pending > 0) "备注待上传 · $pending" else "英文原话 · 中文对照 · 句子批注", style = MaterialTheme.typography.labelMedium)
        }
        Text("看日历 ›", style = MaterialTheme.typography.labelLarge)
    }
    if (open) Dialog(onDismissRequest = { open = false },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnBackPress = false)) {
        Surface(Modifier.fillMaxSize()) { JournalPage(context, git, revision, pending) { open = false } }
    }
}

@Composable
private fun JournalPage(c: Context, git: ListeningGitHub?, revision: Long, pending: Int, close: () -> Unit) {
    val p = remember { JournalQueue.prefs(c) }
    var day by rememberSaveable { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }
    var msg by remember { mutableStateOf("") }
    var index by remember { mutableStateOf(p.getString("index", "[]")!!) }
    var data by remember(day) { mutableStateOf(p.getString("entry:$day", null)) }
    var imported by remember { mutableIntStateOf(0) }
    var restored by remember { mutableIntStateOf(0) }
    val dates = remember(index) { JSONArray(index).rows().sortedByDescending { it.getString("date") } }
    val doc = remember(data, day) { data?.let { parseJournal(it, day) } }
    val notes = remember(day, revision, restored) {
        p.all.filterKeys { it.startsWith("note:") }.values.mapNotNull { runCatching { JSONObject(it.toString()) }.getOrNull() }
            .filter { it.optString("date") == day }.sortedBy { it.optString("createdAt") }.groupBy { it.optString("sentenceId") }
    }
    fun back() { if (day.isEmpty()) close() else day = "" }
    BackHandler { back() }
    LaunchedEffect(day, refresh, git) {
        if (git == null || !git.connected) { msg = "离线 · 请在 English 设置中连接 GitHub"; return@LaunchedEffect }
        JournalQueue.flush(c, git)
        msg = "正在同步…"
        val date = day
        try {
            if (date.isEmpty()) {
                val sync = withContext(Dispatchers.IO) {
                    val raw = git.journalRead("index.json")
                    JSONArray(raw).rows().forEach { LocalDate.parse(it.getString("date")); it.getString("title") }
                    val approved = JSONArray(raw).rows().flatMap { it.optJSONArray("approvedWords")?.strings().orEmpty() }
                    val count = if (approved.isEmpty()) 0 else PronunciationStore.open(c).mergeJournalWords(approved)
                    p.edit().putString("index", raw).apply()
                    raw to count
                }
                index = sync.first
                imported = sync.second
            } else {
                data = withContext(Dispatchers.IO) {
                    val raw = git.journalRead("$date/entry.json")
                    parseJournal(raw, date)
                    p.edit().putString("entry:$date", raw).apply()
                    raw
                }
                withContext(Dispatchers.IO) {
                    git.journalNotes(LocalDate.parse(date)).forEach { file ->
                        val id = file.removeSuffix(".json")
                        if (!p.contains("note:$id")) {
                            val raw = git.journalRead("$date/raw/$file")
                            val note = JSONObject(raw)
                            check(note.getString("id") == id && note.getString("date") == date)
                            note.getString("raw")
                            p.edit().putString("note:$id", raw).apply()
                        }
                    }
                }
                restored++
            }
            msg = ""
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { msg = "未能完整同步 · 已保留本地内容" }
    }
    val overview = rememberLazyListState()
    var selected by rememberSaveable { mutableStateOf("") }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { back() }) { Text(if (day.isEmpty()) "‹ 首页" else "‹ 总览") }
            Text(day.ifEmpty { "口述日记" }, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = { refresh++ }) { Text(if (pending > 0) "重试 · $pending 待传" else "刷新") }
        }
        if (day.isEmpty() && imported > 0) Text("已合入发音消消乐 · $imported 个新词")
        if (msg.isNotEmpty()) Text(msg, style = MaterialTheme.typography.labelSmall)
        if (day.isEmpty()) {
            LazyColumn(state = overview, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                item { JournalCalendar(dates, selected) { selected = it } }
                item { TextButton({ selected = "" }) { Text(if (selected.isEmpty()) "全部日记 · ${dates.size}" else "$selected · 查看全部") } }
                items(dates.filter { selected.isEmpty() || it.getString("date") == selected }) { row ->
                    val date = row.getString("date")
                    Card(onClick = { day = date }, modifier = Modifier.fillMaxWidth()) {
                        Text(date.replace('-', '.') + "   " + row.getString("title"), Modifier.padding(16.dp))
                    }
                }
                if (dates.isEmpty() && msg.isEmpty()) item { Text("还没有口述日记") }
            }
        } else if (doc != null) key(day) { JournalReader(doc, notes, c, git) }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun JournalReader(doc: JSONObject, notes: Map<String, List<JSONObject>>, c: Context, git: ListeningGitHub?) {
    val day = doc.getString("date")
    val rows = remember(doc) { doc.getJSONArray("sentences").rows() }
    val state = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var target by rememberSaveable { mutableIntStateOf(-1) }
    var active by rememberSaveable { mutableStateOf("") }
    val drafts = rememberSaveable { android.os.Bundle() }
    var draft by rememberSaveable { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var selectable by rememberSaveable { mutableStateOf(false) }
    val transition = remember { Animatable(1f) }
    var navigation by remember { mutableStateOf<Job?>(null) }
    fun go(i: Int) {
        navigation?.cancel()
        navigation = scope.launch {
            val distance = i - state.firstVisibleItemIndex
            if (kotlin.math.abs(distance) <= 4) {
                transition.snapTo(1f)
                target = i
                state.animateScrollToItem(i)
            } else {
                transition.animateTo(0f, tween(105))
                try {
                    state.scrollToItem(i)
                    target = i
                } finally {
                    withContext(NonCancellable) { transition.animateTo(1f, tween(195)) }
                }
            }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        TextButton({ go(0) }) { Text("原口述") }
        TextButton({ go(rows.size + 1) }) { Text("中文") }
        TextButton({ go(2 * rows.size + 2) }) { Text("AI 总结") }
        FilledTonalButton(onClick = { selectable = !selectable },
            modifier = Modifier.testTag("journal_mode"), contentPadding = PaddingValues(horizontal = 12.dp)) {
            Text(if (selectable) "完成" else "编辑")
        }
    }
    Text(if (selectable) "编辑 · 长按选词，使用系统复制或翻译" else "查看 · 轻点对照，长按查看批注或写备注",
        style = MaterialTheme.typography.labelSmall, maxLines = 1, color = MaterialTheme.colorScheme.onSurfaceVariant)
    LazyColumn(state = state, modifier = Modifier.testTag("journal_reader").graphicsLayer {
        alpha = transition.value
        translationY = (1f - transition.value) * 12.dp.toPx()
    }, contentPadding = PaddingValues(bottom = 80.dp)) {
        for (side in 0..1) {
            item {
                Text(if (side == 0) doc.getString("title") else "中文意译", Modifier.padding(vertical = 12.dp),
                    style = MaterialTheme.typography.titleLarge)
                if (side == 0) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        listOf("求词 / 待确认", "靠语境", "能懂", "自然").forEachIndexed { i, label ->
                            Column { Text(label, style = MaterialTheme.typography.labelMedium)
                                Box(Modifier.width(30.dp).height(3.dp).background(tones.values.elementAt(i))) }
                        }
                    }
                }
            }
            itemsIndexed(rows, key = { _, sentence -> "$side-" + sentence.getString("id") }) { i, sentence ->
                val id = sentence.getString("id")
                val count = sentence.getJSONArray("ai").length() + notes[id].orEmpty().size
                val index = side * (rows.size + 1) + i + 1
                val other = (1 - side) * (rows.size + 1) + i + 1
                val bg by animateColorAsState(
                    if (target == index) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                    animationSpec = tween(220), label = "journal_sentence")
                val gestures = if (selectable) Modifier else Modifier.combinedClickable(
                    onClick = { go(other) }, onLongClick = { draft = drafts.getString(id).orEmpty(); active = id; failed = false },
                    onClickLabel = "查看对照", onLongClickLabel = "批注和备注")
                Row(Modifier.fillMaxWidth().background(bg, RoundedCornerShape(10.dp)).then(gestures)
                    .padding(horizontal = 6.dp, vertical = 5.dp)) {
                    JournalLine(sentence.getString(if (side == 0) "en" else "zh"), selectable,
                        if (side == 0) sentence.getJSONArray("marks") else null, Modifier.weight(1f))
                    if (count > 0) Text(count.toString(), Modifier.padding(start = 3.dp),
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
        item {
            HorizontalDivider(Modifier.padding(vertical = 16.dp))
            Text("AI 总结", style = MaterialTheme.typography.headlineSmall)
            Text("候选单词", Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleMedium)
            JournalLine(doc.getJSONArray("words").strings().joinToString("  ·  "), selectable, null, Modifier.fillMaxWidth())
            Text("常用短语", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleMedium)
            JournalLine(doc.getJSONArray("phrases").strings().joinToString("  ·  "), selectable, null, Modifier.fillMaxWidth())
        }
        items(doc.getString("summary").split("\n\n")) { JournalLine(it, selectable, null, Modifier.fillMaxWidth().padding(top = 16.dp)) }
        item { Text("自然英文复述", Modifier.padding(vertical = 14.dp), style = MaterialTheme.typography.titleLarge) }
        items(doc.getString("retelling").split("\n\n")) { JournalLine(it, selectable, null, Modifier.fillMaxWidth().padding(bottom = 12.dp)) }
    }
    val sentence = rows.find { it.getString("id") == active } ?: return
    key(active) {
        JournalNoteDialog(sentence, notes[active].orEmpty(), draft, { draft = it; drafts.putString(active, it) }, saving, failed,
            close = { active = "" },
            finish = {
                if (!saving) {
                    if (draft.isBlank()) {
                        drafts.remove(active)
                        draft = ""
                        active = ""
                    } else {
                        saving = true
                        JournalQueue.save(c, git, day, active, draft) { ok ->
                            saving = false
                            failed = !ok
                            if (ok) { drafts.remove(active); active = ""; draft = "" }
                        }
                    }
                }
            })
    }
}

@Composable
private fun JournalNoteDialog(
    sentence: JSONObject, history: List<JSONObject>, draft: String, change: (String) -> Unit,
    saving: Boolean, failed: Boolean, close: () -> Unit, finish: () -> Unit,
) {
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val feedback = remember(sentence) { sentence.getJSONArray("ai").strings().map(::journalFeedback) }
    var fieldFocused by remember { mutableStateOf(false) }
    var destination by remember { mutableIntStateOf(-1) }
    var scrollJob by remember { mutableStateOf<Job?>(null) }
    val inputIndex = 4
    Dialog(
        onDismissRequest = { if (!saving) close() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val focus = LocalFocusManager.current
        val keyboard = LocalSoftwareKeyboardController.current
        fun jump(index: Int) {
            if (index != inputIndex) {
                focus.clearFocus(force = true)
                keyboard?.hide()
            }
            scrollJob?.cancel()
            scrollJob = scope.launch {
                destination = index
                list.animateScrollToItem(index)
                delay(550)
                destination = -1
            }
        }
        // Stay at the input as the IME changes the viewport, without opening it on entry.
        LaunchedEffect(fieldFocused, list.layoutInfo.viewportEndOffset) {
            if (fieldFocused) list.scrollToItem(inputIndex)
        }
        Box(Modifier.fillMaxSize().systemBarsPadding().imePadding().padding(12.dp),
            contentAlignment = Alignment.Center) {
            Surface(Modifier.widthIn(max = 600.dp).fillMaxWidth().heightIn(max = 660.dp),
                shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Column {
                    Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 10.dp, top = 6.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("句子批注", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        TextButton(onClick = close, enabled = !saving) { Text("关闭") }
                        Button(onClick = finish, enabled = !saving, modifier = Modifier.testTag("journal_done")) {
                            Text(if (saving) "保存中" else "完成")
                        }
                    }
                    HorizontalDivider(Modifier.padding(top = 4.dp))
                    Row(Modifier.weight(1f).fillMaxWidth().padding(start = 10.dp, end = 6.dp, bottom = 6.dp)) {
                        LazyColumn(Modifier.weight(1f).fillMaxHeight().testTag("journal_note_content"),
                            state = list, contentPadding = PaddingValues(vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            item("ai") {
                                NoteSection(0 == destination, "批注", ai = true) {
                                    if (feedback.isEmpty()) Text("暂无 AI 批注", style = MaterialTheme.typography.bodyMedium)
                                    feedback.forEachIndexed { number, parts ->
                                        if (number > 0) HorizontalDivider(Modifier.padding(vertical = 6.dp))
                                        parts.forEach { part ->
                                            if (part.label.isNotBlank()) Text(part.label,
                                                color = if (part.label == "推荐说法") MaterialTheme.colorScheme.primary
                                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                                style = MaterialTheme.typography.labelMedium)
                                            JournalFeedbackText(part)
                                        }
                                    }
                                }
                            }
                            item("en") {
                                NoteSection(1 == destination, "英文原话") {
                                    JournalLine(sentence.getString("en"), true, sentence.getJSONArray("marks"), Modifier.fillMaxWidth())
                                }
                            }
                            item("zh") {
                                NoteSection(2 == destination, "中文意译") {
                                    JournalLine(sentence.getString("zh"), true, null, Modifier.fillMaxWidth())
                                }
                            }
                            item("mine") {
                                if (history.isNotEmpty()) NoteSection(3 == destination, "我的备注 · ${history.size}") {
                                    history.forEachIndexed { i, note ->
                                        if (i > 0) HorizontalDivider()
                                        JournalLine(note.getString("raw"), true, null, Modifier.fillMaxWidth())
                                    }
                                }
                            }
                            item("input") {
                                NoteSection(inputIndex == destination, "写备注") {
                                    OutlinedTextField(value = draft, onValueChange = change, enabled = !saving,
                                        modifier = Modifier.fillMaxWidth().testTag("journal_note_input")
                                            .onFocusChanged { fieldFocused = it.isFocused },
                                        minLines = 2, maxLines = 5, isError = failed,
                                        placeholder = { Text("补充原意、想用的词…") },
                                        supportingText = { Text(if (failed) "未能保存，请重试" else "点完成保存原话，后台上传") },
                                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                        keyboardActions = KeyboardActions(onDone = { finish() }))
                                }
                            }
                        }
                        Column(Modifier.width(52.dp).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                            IconButton({ jump(0) }) { Icon(Icons.Filled.VerticalAlignTop, contentDescription = "置顶") }
                            val current = if (destination >= 0) destination else if (!list.canScrollForward &&
                                list.canScrollBackward) inputIndex else list.firstVisibleItemIndex
                            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                                horizontalAlignment = Alignment.CenterHorizontally) {
                                listOf("批注", "原文", "译文", "我的", "输入").forEachIndexed { i, title ->
                                    if (i != 3 || history.isNotEmpty()) {
                                        val chosen = current == i
                                        Surface(onClick = { jump(i) }, shape = RoundedCornerShape(14.dp),
                                            modifier = Modifier.fillMaxWidth().heightIn(min = 46.dp),
                                            color = if (chosen) MaterialTheme.colorScheme.primaryContainer else Color.Transparent) {
                                            Box(Modifier.padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                                                Text(title, style = MaterialTheme.typography.labelLarge,
                                                    color = if (chosen) MaterialTheme.colorScheme.onPrimaryContainer
                                                        else MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                        }
                                    }
                                }
                            }
                            IconButton({ jump(inputIndex) }) {
                                Icon(Icons.Filled.VerticalAlignBottom, contentDescription = "置底到输入框")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NoteSection(highlight: Boolean, label: String, ai: Boolean = false, content: @Composable () -> Unit) {
    val bg by animateColorAsState(if (highlight) MaterialTheme.colorScheme.secondaryContainer
        else MaterialTheme.colorScheme.surfaceContainer, label = "note_anchor")
    Column(Modifier.fillMaxWidth().background(bg, RoundedCornerShape(16.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (ai) Text("AI", color = tones.getValue("r"), style = MaterialTheme.typography.titleSmall)
            Text(label, style = MaterialTheme.typography.titleSmall)
        }
        content()
    }
}

@Composable
private fun JournalFeedbackText(part: JournalFeedbackPart) {
    val accent = MaterialTheme.colorScheme.primary.toArgb()
    val body = part.body
    val styled = remember(body, accent) {
        android.text.SpannableString(body.text).apply {
            body.spans.forEach { span ->
                fun applyStyle(style: Any) = setSpan(style, span.start, span.end, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                if (span.style == AiSpanStyle.BOLD) {
                    applyStyle(android.text.style.StyleSpan(android.graphics.Typeface.BOLD))
                } else {
                    applyStyle(android.text.style.UnderlineSpan())
                    applyStyle(android.text.style.ForegroundColorSpan(accent))
                }
            }
        }
    }
    val ink = if (part.label == "原表达") MaterialTheme.colorScheme.onSurfaceVariant else LocalContentColor.current
    val size = if (part.label == "原表达" || part.label == "原因") 16f else 18f
    AndroidView(factory = { context -> JournalText(context).apply { setTextIsSelectable(true) } },
        modifier = Modifier.fillMaxWidth(), update = { view ->
            if (view.tag !== styled) {
                view.tag = styled
                view.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, size)
                view.text = styled
            }
            view.setTextColor(ink.toArgb())
        })
}

@Composable
private fun JournalCalendar(dates: List<JSONObject>, selected: String, pick: (String) -> Unit) {
    if (dates.isEmpty()) return
    val categories = remember {
        val labels = listOf("待确认", "靠语境", "能懂", "自然")
        JSONArray(tones.values.mapIndexed { i, color ->
            JSONObject().put("label", labels[i]).put("color", "#%06X".format(color.toArgb() and 0xFFFFFF))
        })
    }
    val days = remember(dates) {
        JSONArray(dates.map { row ->
            val totals = row.optJSONObject("markCounts")
            JSONObject().put("day", row.getString("date"))
                .put("counts", JSONArray(tones.keys.map { totals?.optInt(it, 0) ?: 0 }))
        })
    }
    val end = maxOf(LocalDate.now(ZoneId.of("Asia/Shanghai")), LocalDate.parse(dates.first().getString("date")))
    AndroidView(
        factory = { FourQuadrantCalendar(it) },
        modifier = Modifier.fillMaxWidth().height(252.dp).testTag("journal_calendar"),
        onReset = null,
        onRelease = { it.onDaySelected = null; it.destroy() },
        update = { view ->
            view.onDaySelected = { date ->
                if (dates.any { it.getString("date") == date }) pick(if (date == selected) "" else date)
            }
            val key = days to end
            if (view.tag != key) {
                view.tag = key
                view.setCalendar("口述日记", categories, days, intArrayOf(3, 10, 25),
                    selected = selected.ifEmpty { null }, focusLatest = selected.isEmpty(),
                    options = JSONObject().put("start", end.minusDays(365).toString()).put("end", end.toString())
                        .put("help", "过去 366 天，每格四色对应四类下划线。颜色越深，标记越多。点日期筛选，再点取消。"))
            } else view.selectDay(selected.ifEmpty { null })
        }
    )
}

// Keep exactly the same text layout when native selection is enabled or disabled.
@SuppressLint("AppCompatCustomView")
private class JournalText(context: Context) : android.widget.TextView(context) {
    private val pen = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    var marks: JSONArray? = null
        set(value) { if (field !== value) { field = value; invalidate() } }

    init {
        background = null
        setPadding(0, 0, 0, 0)
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 18f)
        setLineSpacing(0f, 1.32f)
        gravity = android.view.Gravity.TOP or android.view.Gravity.START
        setTextIsSelectable(false)
        isClickable = false
        isLongClickable = false
        isFocusable = false
    }

    override fun onDraw(canvas: android.graphics.Canvas) {
        super.onDraw(canvas)
        val lines = layout ?: return
        val spans = marks ?: return
        val density = resources.displayMetrics.density
        pen.strokeWidth = 1.8f * density
        repeat(spans.length()) { i ->
            val mark = spans.getJSONArray(i)
            pen.color = tones.getValue(mark.getString(2)).toArgb()
            val start = mark.getInt(0)
            val end = mark.getInt(1)
            for (line in lines.getLineForOffset(start)..lines.getLineForOffset(end - 1)) {
                val a = maxOf(start, lines.getLineStart(line))
                val b = minOf(end, lines.getLineVisibleEnd(line))
                if (a >= b) continue
                val x = lines.getPrimaryHorizontal(a)
                val right = if (b == lines.getLineEnd(line)) lines.getLineRight(line) else lines.getPrimaryHorizontal(b)
                val y = lines.getLineBaseline(line) + 3.5f * density
                canvas.drawLine(x, y, right, y, pen)
            }
        }
    }
}

@Composable
private fun JournalLine(value: String, selectable: Boolean, marks: JSONArray?, modifier: Modifier) {
    val ink = LocalContentColor.current.toArgb()
    AndroidView(factory = { JournalText(it) }, modifier = modifier, update = { view ->
        if (view.isTextSelectable != selectable) {
            view.clearFocus()
            view.setTextIsSelectable(selectable)
            view.isClickable = selectable
            view.isLongClickable = selectable
            view.isFocusableInTouchMode = selectable
            view.isFocusable = selectable
        }
        if (view.text.toString() != value) view.text = value
        view.setTextColor(ink)
        view.marks = marks
    })
}
