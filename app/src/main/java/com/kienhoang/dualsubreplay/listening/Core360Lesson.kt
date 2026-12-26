package com.kienhoang.dualsubreplay.listening

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.Alignment
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers

internal const val CORE_360_GOAL = "core360"
internal data class Core360Line(val word: String, val sentence: String?, val meaning: String)
internal val coreStarterLines = """
leave|I have to leave now.|To go away from a place.
bring|Don't forget to bring your keys.|To take something or someone with you to a place.
change|I changed my mind.|To make something different or become different.
feel|I don't feel well today.|To know something from what your body or mind tells you.
help|Could you help me with this?|To make something easier for someone to do.
ask|Can I ask you something?|To say a question to someone.
happen|What happened yesterday?|To take place.
try|Let me try again.|To do something to see if you can do it.
need|I need help.|To have to have something.
show|Can you show me how it works?|To let someone see or learn something.
put|Where should I put this?|To move something to a place and leave it there.
keep|You can keep the change.|To have something and not give it back.
meet|Let's meet after work.|To come together with someone.
call|I'll call you when I get home.|To speak to someone on the phone.
hear|I can't hear you very well.|To notice a sound with your ears.
look|I'm looking for my phone.|To try to find something.
find|I can't find my keys.|To see or get something you were looking for.
turn|Turn off the light, please.|In “turn off”: to make a light or machine stop working.
close|Please close the door.|To move something so it is not open.
take|Take your time.|In “take your time”: to do something without going too fast.
let|I'll let you know.|In “let someone know”: to tell them something.
work|It doesn't work anymore.|To do what it is made to do.
come|Can you come at eight?|To move to the place where someone is.
go|I have to go home.|To move from one place to another.
expect|I expect to finish work at nine.|To think something will happen.
continue|It rained, but we continued walking.|To keep doing something.
almost|I almost missed the bus.|Very close to happening, but it did not happen.
cause|The rain caused a delay.|To make something happen.
effect|The coffee kept me awake. That was its effect.|What happens because of something else.
think|I think we're early.|To have an idea or opinion about something.
open|Can you open the window?|To move something so people or air can go through.
tell|Tell me what happened.|To give someone information in words.
give|I'll give you a call tomorrow.|To let someone have something.
make|I'll make some tea.|To get something ready or create it.
see|See you tomorrow.|To meet someone again.
know|I don't know the answer.|To have information in your mind.
""".trim().lineSequence().map { row ->
    val (word, sentence, meaning) = row.split('|', limit = 3)
    Core360Line(word, sentence, meaning)
}.toList()

// Fixed translations of the exact starter definitions, not the headwords.
internal val core360StarterChinese: Map<String, String> = mapOf(
    "leave" to "离开某个地方。",
    "bring" to "把某物或某人带到某个地方。",
    "change" to "使某物变得不同，或自身发生变化。",
    "feel" to "通过身体或内心的感受而察觉某事。",
    "help" to "使某人更容易做某事。",
    "ask" to "向某人提出问题。",
    "happen" to "发生。",
    "try" to "尝试做某事，看看能不能做到。",
    "need" to "必须拥有或得到某物。",
    "show" to "让某人看到或了解某事。",
    "put" to "把某物移到某处并留在那里。",
    "keep" to "保留某物，不把它归还。",
    "meet" to "与某人见面。",
    "call" to "通过电话与某人交谈。",
    "hear" to "用耳朵听到声音。",
    "look" to "试图找到某样东西。",
    "find" to "看到或得到自己一直在找的东西。",
    "turn" to "在 turn off 中：使灯或机器停止运行。",
    "close" to "移动某物，使它不再处于打开状态。",
    "take" to "在 take your time 中：慢慢做某事，不必太快。",
    "let" to "在 let someone know 中：告诉某人某件事。",
    "work" to "发挥它原本应有的作用。",
    "come" to "来到某人所在的地方。",
    "go" to "从一个地方移动到另一个地方。",
    "expect" to "认为某事将会发生。",
    "continue" to "继续做某事。",
    "almost" to "差一点发生，但最终没有发生。",
    "cause" to "使某事发生。",
    "effect" to "由于其他事情而产生的结果。",
    "think" to "对某事有某种想法或看法。",
    "open" to "打开某物，使人或空气能够通过。",
    "tell" to "用语言向某人提供信息。",
    "give" to "让某人得到某样东西。",
    "make" to "准备好或创造出某物。",
    "see" to "再次与某人见面。",
    "know" to "头脑中掌握某些信息。",
).let { byWord -> coreStarterLines.associate { it.meaning to byWord.getValue(it.word) } }

// Published English/core360 roster. Retain the existing 36 starter positions when migrating.
private val core360PublishedMembers = """
the be and of to a in have it you he for they not that we on with
this i do as at she but from by will or say go so all if one would
about can which there know more get who like when think make time see what up some other
out good people year take no well because very just come could work use than now then also
into only look want give first new way find over any after day where thing most should need
much right how back mean even may here many such last child tell really call before company through
down show life man change place long between feel too still problem write same lot great try leave
number both own part point little help ask meet start talk something put another become interest country old
each school late high different off next end live why while world week play might must home never
include course house report group case woman around book family seem let again kind keep hear system every
question during always big set small study follow begin important since run under turn few bring early hand
state move money fact however area provide name read friend month large business without information open order government
word issue market pay build hold service against believe second though yes love increase job plan result away
example happen offer young close program lead buy understand thank far today hour student face hope idea cost
less room until reason form spend head car learn level person experience once member enough bad city night
able support whether line present side quite although sure term least age low speak within process public often
train possible actually rather view together consider price parent hard party local control already concern product lose story
almost continue stand whole yet rate care expect effect sort ever anything cause fall deal water send allow
soon watch base probably suggest past power test visit center grow nothing return mother walk matter mind value
office record stay force stop several light develop remember bit share real answer sit figure letter decide language
""".trim().split(' ', '\n').filter { it.isNotBlank() }
internal fun core360Roster(): List<String> =
    (coreStarterLines.map { it.word } + core360PublishedMembers).distinct().also { require(it.size == 360) }

internal enum class Core360Status(val label: String) {
    NEW("未作答"), GREEN("首次通过"), RED("未通过"), YELLOW("纠错后通过")
}
internal fun core360Status(state: WordDrillState?, legacyPassed: Boolean = false): Core360Status = when {
    state == null -> if (legacyPassed) Core360Status.GREEN else Core360Status.NEW
    state.selected != null -> if (state.wrong.isEmpty()) Core360Status.GREEN else Core360Status.YELLOW
    state.wrong.isNotEmpty() || state.revealed -> Core360Status.RED
    else -> Core360Status.NEW
}

internal fun core360Lines(snapshot: DictionarySnapshot): List<Core360Line> {
    val covered = coreStarterLines.map { it.word }.toSet()
    val members = core360Roster()
    return coreStarterLines + members.filterNot { it in covered }.mapNotNull { word ->
        val entry = snapshot.lookup(word).firstOrNull() ?: return@mapNotNull null
        val sense = entry.senses.firstOrNull() ?: return@mapNotNull null
        Core360Line(word, sense.examples.firstOrNull { it.isNotBlank() }, sense.definition)
    }
}

internal fun core360NextPending(roster: List<String>, position: Int, completed: (String) -> Boolean): String? =
    roster.drop(position + 1).firstOrNull { !completed(it) }
        ?: roster.take(position).firstOrNull { !completed(it) }

internal fun coreLessonResume(rows: List<Core360Line>, cursor: String, completed: Set<String>): Int {
    val saved = rows.indexOfFirst { it.word == cursor }
    return if (saved >= 0) saved else rows.indexOfFirst { it.word !in completed }.coerceAtLeast(0)
}

@Composable
internal fun Core360LessonDialog(
    store: ListeningStore,
    snapshot: DictionarySnapshot? = null,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    var loaded by remember(snapshot) { mutableStateOf(snapshot) }
    var cachedError by remember { mutableStateOf(false) }
    var lookupWord by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(context, snapshot) {
        if (snapshot == null) {
            loaded = withContext(Dispatchers.IO) {
                try {
                    val cache = OfflineDictionaryCache(context)
                    try { cache.readSnapshot() } finally { cache.close() }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { null }
            }
            if (loaded == null) {
                cachedError = true
                loaded = DictionarySnapshot.Empty
            }
        }
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("360 高频词", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = onClose) { Text("退出课程") }
                }
                val current = loaded
                if (current == null) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text("正在读取离线词包…")
                } else {
                    if (cachedError) Text("离线词包读取失败，仍可练内置词。", style = MaterialTheme.typography.labelMedium)
                    Core360LessonPage(current, store, Modifier.weight(1f), onLookupWord = { lookupWord = it })
                }
            }
        }
    }
    lookupWord?.let { word ->
        DictionaryWorkspaceDialog(store, revision = 0, initialWord = word, onClose = { lookupWord = null })
    }
}

@Composable
private fun Core360LessonPage(
    snapshot: DictionarySnapshot,
    store: ListeningStore,
    modifier: Modifier = Modifier,
    onLookupWord: (String) -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("core360_sentence_lesson", Context.MODE_PRIVATE) }
    val roster = remember { core360Roster() }
    val lines = remember(snapshot) { core360Lines(snapshot).associateBy { it.word } }
    fun attemptKey(word: String) = "answer_v1:" + word
    // A fixed word ID, not a transient composition or changing list index, owns each saved card.
    val records = remember(prefs) {
        mutableStateMapOf<String, Pair<WordListeningQuestion, WordDrillAttempt>>().apply {
            for (word in roster) {
                val raw = prefs.getString(attemptKey(word), null)
                val q = WordDrillAttempt.restoreQuestion(raw, word) ?: continue
                put(word, q to WordDrillAttempt.decode(raw, q))
            }
        }
    }
    var legacyPassed by remember { mutableStateOf(prefs.getStringSet("checked_v2", emptySet()).orEmpty().toSet()) }
    fun status(word: String) = core360Status(records[word]?.second?.state, word in legacyPassed)
    fun completed(word: String) = status(word) in setOf(Core360Status.GREEN, Core360Status.YELLOW)
    var resume by remember {
        val saved = (prefs.getString("resume_cursor_v2", null) ?: prefs.getString("cursor", null))?.takeIf { it in roster }
        val next = if (saved != null && completed(saved)) core360NextPending(roster, roster.indexOf(saved), ::completed) else saved
        mutableStateOf(next ?: roster.firstOrNull { !completed(it) } ?: roster.last())
    }
    var cursor by remember { mutableStateOf(resume) }
    var visit by remember { mutableIntStateOf(0) }
    val index = roster.indexOf(cursor).coerceAtLeast(0)
    val word = roster[index]
    val line = lines[word]
    val question = remember(snapshot, word, visit) {
        records[word]?.first ?: line?.let { dictionaryDrillQuestion(snapshot, it.word, it.meaning, it.sentence) }
    }
    val scope = rememberCoroutineScope()
    fun jump(to: Int) {
        if (to !in roster.indices) return
        visit++
        cursor = roster[to]
    }
    fun continueFrom(unavailableOrRevealed: Boolean = false) {
        // Back, grid and historical browsing never replace the saved point of progress.
        if (word != resume) { jump(roster.indexOf(resume)); return }
        if (unavailableOrRevealed) {
            val pending = core360NextPending(roster, index, ::completed) ?: return
            resume = pending
            prefs.edit().putString("resume_cursor_v2", resume).apply()
            jump(roster.indexOf(pending))
        }
    }
    fun save(q: WordListeningQuestion, answer: WordDrillAttempt) {
        val completedAt = System.currentTimeMillis()
        val previouslyCompleted = completed(word)
        cursor = word
        records[word] = q to answer
        legacyPassed = legacyPassed - word
        if (word == resume && !previouslyCompleted && completed(word))
            resume = core360NextPending(roster, index, ::completed) ?: word
        prefs.edit().putString("resume_cursor_v2", resume).putStringSet("checked_v2", legacyPassed)
            .putString(attemptKey(word), answer.encode(q)).apply {
                if (completed(word)) {
                    if (!previouslyCompleted || !prefs.contains("completed_at:" + word))
                        putLong("completed_at:" + word, completedAt)
                } else remove("completed_at:" + word)
            }.apply()
        if (!previouslyCompleted && completed(word)) scope.launch(Dispatchers.IO) { store.recordCore360Practice(word, completedAt) }
    }
    val green = roster.count { status(it) == Core360Status.GREEN }
    val red = roster.count { status(it) == Core360Status.RED }
    val yellow = roster.count { status(it) == Core360Status.YELLOW }
    val progress: @Composable () -> Unit = {
        HorizontalDivider()
        Text("通过 ${green + yellow}/360 · 绿 $green · 红 $red · 黄 $yellow · 未做 ${360 - green - red - yellow}",
            style = MaterialTheme.typography.labelSmall, modifier = Modifier.testTag("core360_summary"))
        LinearProgressIndicator(progress = { (green + yellow) / 360f }, modifier = Modifier.fillMaxWidth())
        Core360ProgressGrid(roster.map(::status), index, ::jump)
        if (green + yellow == 360) Text("360 词首次训练已完成。复习请进入独立记忆曲线。",
            style = MaterialTheme.typography.labelSmall)
        else if (lines.size < 360) Text("离线可练 ${lines.size}/360 词；未同步词仍保留固定位置。",
            style = MaterialTheme.typography.labelSmall)
    }
    Column(modifier.fillMaxWidth().testTag("core360_lesson_page"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val reviewing = word != resume
        val passedAtEntry = remember(word, visit) { completed(word) && records[word] != null }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("第 ${index + 1} / 360 · 第 ${index / 12 + 1} 课", Modifier.weight(1f).testTag("core360_position"),
                style = MaterialTheme.typography.titleMedium)
            if (reviewing) TextButton(onClick = { jump(roster.indexOf(resume)) }) { Text("回到续做") }
        }
        if (passedAtEntry) Text("历史答题回看", style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary)
        if (question == null) {
            Column(Modifier.weight(1f).fillMaxWidth().imePadding().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text("该词的离线词条尚未同步。")
                Row {
                    TextButton(enabled = index > 0, onClick = { jump(index - 1) }) { Text("上一词") }
                    TextButton(enabled = reviewing || core360NextPending(roster, index, ::completed) != null,
                        onClick = { continueFrom(unavailableOrRevealed = true) }) { Text(if (reviewing) "回到续做" else "下一词") }
                }
                progress()
            }
        } else key(visit, word) {
            Column(Modifier.weight(1f)) {
                if (word in legacyPassed && records[word] == null)
                    Text("旧版仅保留通过记录，原选项无法恢复。", style = MaterialTheme.typography.labelSmall)
                WordListeningMeaningDrill(question, Modifier.weight(1f),
                    savedAttempt = records[word]?.second,
                    onAttemptChanged = { answer -> save(question, answer) },
                    onLookupWord = onLookupWord,
                    onBack = if (index > 0) ({ jump(index - 1) }) else null,
                    definitionFor = { drillDefinition(snapshot, it) },
                    historyReadOnly = passedAtEntry,
                    answerChinese = core360StarterChinese,
                    nextLabel = if (passedAtEntry || reviewing) "回到续做" else "继续",
                    afterCard = progress,
                    onNext = { continueFrom(unavailableOrRevealed = true) }
                )
            }
        }
    }
}

/** Only seed missing review schedules. This does not create a review attempt or mutate initial training. */
internal fun core360ReviewSeeds(context: Context, cards: List<DictionaryStudyCard>, existing: Set<String>, now: Long):
    Map<String, Pair<String, Fsrs6.Memory>> {
    val prefs = context.getSharedPreferences("core360_sentence_lesson", Context.MODE_PRIVATE)
    val legacy = prefs.getStringSet("checked_v2", emptySet()).orEmpty()
    return cards.mapNotNull { card ->
        if (card.id in existing) return@mapNotNull null
        val raw = prefs.getString("answer_v1:" + card.word, null)
        val q = WordDrillAttempt.restoreQuestion(raw, card.word)
        val state = q?.let { WordDrillAttempt.decode(raw, it).state }
        val status = core360Status(state, card.word in legacy)
        val grade = when (status) {
            Core360Status.GREEN -> 3
            Core360Status.YELLOW -> 2
            else -> return@mapNotNull null
        }
        val at = prefs.getLong("completed_at:" + card.word, now).coerceIn(1L, now)
        val day = java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.of("Asia/Shanghai")).toLocalDate().toString()
        card.id to (card.word to Fsrs6.review(null, grade, at, day))
    }.toMap()
}

@Composable
private fun Core360ProgressGrid(statuses: List<Core360Status>, current: Int, onSelect: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < .45f
    val green = if (dark) Color(0xFF83E5A4) else Color(0xFF25864D)
    val yellow = if (dark) Color(0xFFEAC34A) else Color(0xFFB88900)
    val red = colors.error
    val gray = colors.surfaceVariant
    val shape = RoundedCornerShape(2.dp)
    var expanded by remember { mutableStateOf(false) }

    fun color(status: Core360Status) = when (status) {
        Core360Status.GREEN -> green
        Core360Status.YELLOW -> yellow
        Core360Status.RED -> red
        Core360Status.NEW -> gray
    }

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(Core360Status.GREEN to "初过", Core360Status.RED to "未过",
                Core360Status.YELLOW to "纠错", Core360Status.NEW to "未做").forEach { (status, label) ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    Box(Modifier.size(6.dp).background(color(status), shape))
                    Text(label, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        TextButton(onClick = { expanded = true }) { Text("放大") }
    }
    Column(Modifier.fillMaxWidth().testTag("core360_progress_grid"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        statuses.chunked(30).forEachIndexed { row, group ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                group.forEachIndexed { cell, status ->
                    val i = row * 30 + cell
                    Box(Modifier.weight(1f).height(7.dp).background(color(status), shape)
                        .border(if (i == current) 2.dp else 0.dp, colors.onSurface, shape)
                        .clickable { onSelect(i) }
                        .semantics { contentDescription = "第 ${i + 1} 词：${status.label}" }
                        .testTag("core360_dot_${i + 1}"))
                }
            }
        }
    }
    if (expanded) AlertDialog(
        onDismissRequest = { expanded = false }, title = { Text("360 词总览") },
        text = {
            LazyVerticalGrid(columns = GridCells.Fixed(8), modifier = Modifier.heightIn(max = 400.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(statuses.size, key = { it }) { i ->
                    Box(Modifier.height(39.dp).background(color(statuses[i]), shape)
                        .border(if (i == current) 2.dp else 0.dp, colors.onSurface, shape)
                        .clickable { expanded = false; onSelect(i) }
                        .semantics { contentDescription = "第 ${i + 1} 词：${statuses[i].label}" },
                        contentAlignment = Alignment.Center) {
                        val foreground = if (color(statuses[i]).luminance() > .42f) Color.Black else Color.White
                        Text((i + 1).toString(), color = foreground, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { expanded = false }) { Text("关闭") } })
}
