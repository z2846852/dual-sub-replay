package com.kienhoang.dualsubreplay.listening

import android.content.Context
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.*
import androidx.compose.ui.text.style.BaselineShift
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
    var month by rememberSaveable { mutableStateOf("") }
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
            val ym = YearMonth.parse(month.ifEmpty { dates.firstOrNull()?.getString("date")?.take(7) ?: YearMonth.now().toString() })
            val available = dates.map { it.getString("date") }.toSet()
            LazyColumn(state = overview, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                item {
                    Card(Modifier.fillMaxWidth()) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween) {
                            TextButton({ month = ym.minusMonths(1).toString(); selected = "" }) { Text("‹ 上月") }
                            Text("$ym", style = MaterialTheme.typography.titleLarge)
                            TextButton({ month = ym.plusMonths(1).toString(); selected = "" }) { Text("下月 ›") }
                        }
                        Row { "一二三四五六日".forEach { Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { Text("$it") } } }
                        val offset = ym.atDay(1).dayOfWeek.value - 1
                        repeat((offset + ym.lengthOfMonth() + 6) / 7) { week ->
                            Row {
                                repeat(7) { col ->
                                    val n = week * 7 + col - offset + 1
                                    val key = if (n in 1..ym.lengthOfMonth()) ym.atDay(n).toString() else ""
                                    val has = key in available
                                    Box(Modifier.weight(1f).height(42.dp).padding(2.dp)
                                        .background(when { !has -> Color.Transparent; selected == key -> MaterialTheme.colorScheme.primary
                                            else -> MaterialTheme.colorScheme.primaryContainer }, RoundedCornerShape(12.dp))
                                        .clickable(enabled = has) { selected = if (selected == key) "" else key },
                                        contentAlignment = Alignment.Center) {
                                        if (key.isNotEmpty()) Text("$n", color = when {
                                            selected == key -> MaterialTheme.colorScheme.onPrimary
                                            has -> MaterialTheme.colorScheme.onPrimaryContainer
                                            else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .6f)
                                        })
                                    }
                                }
                            }
                        }
                    }
                }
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
    var editing by rememberSaveable { mutableStateOf(false) }
    var draft by rememberSaveable { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    fun go(i: Int) { target = i; scope.launch { state.scrollToItem(i) } }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        TextButton({ go(0) }) { Text("原口述") }
        TextButton({ go(rows.size + 1) }) { Text("中文") }
        TextButton({ go(2 * rows.size + 2) }) { Text("AI 总结") }
    }
    LazyColumn(state = state, contentPadding = PaddingValues(bottom = 80.dp)) {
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
                    Text("轻点对照原句和译文 · 长按看批注或写备注", Modifier.padding(vertical = 10.dp),
                        style = MaterialTheme.typography.bodySmall)
                }
            }
            itemsIndexed(rows, key = { _, sentence -> "$side-" + sentence.getString("id") }) { i, sentence ->
                val id = sentence.getString("id")
                val count = sentence.getJSONArray("ai").length() + notes[id].orEmpty().size
                val index = side * (rows.size + 1) + i + 1
                val other = (1 - side) * (rows.size + 1) + i + 1
                val bg = if (target == index) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent
                val marks = sentence.getJSONArray("marks")
                var layout by remember(sentence) { mutableStateOf<TextLayoutResult?>(null) }
                val line = buildAnnotatedString {
                    append(sentence.getString(if (side == 0) "en" else "zh"))
                    if (count > 0) withStyle(SpanStyle(color = MaterialTheme.colorScheme.primary, fontSize = 12.sp,
                        baselineShift = BaselineShift.Superscript)) { append(" $count") }
                }
                Text(line, fontSize = 18.sp, lineHeight = 30.sp, onTextLayout = { layout = it },
                    modifier = Modifier.fillMaxWidth().background(bg, RoundedCornerShape(10.dp))
                        .combinedClickable(onClick = { go(other) }, onLongClick = { active = id; failed = false },
                            onClickLabel = "查看对照", onLongClickLabel = "批注和备注")
                        .padding(horizontal = 6.dp, vertical = 5.dp).drawWithContent {
                            drawContent()
                            val result = layout
                            if (side == 0 && result != null && result.layoutInput.text == line) {
                                repeat(marks.length()) { j ->
                                    val mark = marks.getJSONArray(j)
                                    val color = tones.getValue(mark.getString(2))
                                    for (pos in mark.getInt(0) until mark.getInt(1)) {
                                        val rect = result.getBoundingBox(pos)
                                        val y = result.getLineBaseline(result.getLineForOffset(pos)) + 4.dp.toPx()
                                        drawLine(color, Offset(rect.left, y), Offset(rect.right, y), 2.dp.toPx())
                                    }
                                }
                            }
                        })
            }
        }
        item {
            HorizontalDivider(Modifier.padding(vertical = 16.dp))
            Text("AI 总结", style = MaterialTheme.typography.headlineSmall)
            Text("候选单词", Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleMedium)
            Text(doc.getJSONArray("words").strings().joinToString("  ·  "), color = MaterialTheme.colorScheme.primary)
            Text("常用短语", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleMedium)
            Text(doc.getJSONArray("phrases").strings().joinToString("  ·  "))
        }
        items(doc.getString("summary").split("\n\n")) { Text(it, Modifier.padding(top = 16.dp)) }
        item { Text("自然英文复述", Modifier.padding(vertical = 14.dp), style = MaterialTheme.typography.titleLarge) }
        items(doc.getString("retelling").split("\n\n")) { Text(it, Modifier.padding(bottom = 12.dp)) }
    }
    val sentence = rows.find { it.getString("id") == active } ?: return
    if (!editing) AlertDialog(
        onDismissRequest = { active = "" },
        title = { Text("句子批注") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(sentence.getString("en"))
                Text(sentence.getString("zh"))
                HorizontalDivider()
                sentence.getJSONArray("ai").strings().forEach { Text("AI  ·  $it", color = tones.getValue("r")) }
                notes[active].orEmpty().forEach { Text("我  ·  " + it.getString("raw")) }
                if (sentence.getJSONArray("ai").length() == 0 && notes[active].isNullOrEmpty()) Text("暂无批注")
            }
        },
        dismissButton = { TextButton({ active = "" }) { Text("关闭") } },
        confirmButton = { Button({ editing = true; draft = "" }) { Text("＋ 备注") } }
    ) else AlertDialog(
        onDismissRequest = { if (!saving) editing = false },
        title = { Text("追加原话") },
        text = { OutlinedTextField(draft, { draft = it }, enabled = !saving, minLines = 3, maxLines = 8,
            isError = failed, supportingText = { Text(if (failed) "未能保存，请重试" else "保留原文 · 保存后自动上传") }) },
        dismissButton = { TextButton({ editing = false }, enabled = !saving) { Text("取消") } },
        confirmButton = { Button(enabled = !saving && draft.isNotBlank(), onClick = {
            saving = true
            JournalQueue.save(c, git, day, active, draft) { ok ->
                saving = false
                failed = !ok
                if (ok) { editing = false; active = ""; draft = "" }
            }
        }) { Text("保存") } }
    )
}
