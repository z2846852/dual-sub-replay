package com.kienhoang.dualsubreplay.listening

import android.content.Context
import androidx.compose.foundation.layout.*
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

internal fun core360Lines(snapshot: DictionarySnapshot): List<Core360Line> {
    val covered = coreStarterLines.map { it.word }.toSet()
    val members = snapshot.goals.firstOrNull { it.id == CORE_360_GOAL }?.members.orEmpty().distinct()
    return coreStarterLines + members.filterNot { it in covered }.mapNotNull { word ->
        val entry = snapshot.lookup(word).firstOrNull() ?: return@mapNotNull null
        val sense = entry.senses.firstOrNull() ?: return@mapNotNull null
        Core360Line(word, sense.examples.firstOrNull { it.isNotBlank() }, sense.definition)
    }
}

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
                    Core360LessonPage(current, store, Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun Core360LessonPage(snapshot: DictionarySnapshot, store: ListeningStore, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("core360_sentence_lesson", Context.MODE_PRIVATE) }
    val lines = remember(snapshot) { core360Lines(snapshot) }
    var cursor by remember { mutableStateOf(prefs.getString("cursor", "").orEmpty()) }
    // The old "seen" flag was just tapping Next. Preserve the cursor, not unverified completion.
    var passed by remember { mutableStateOf(prefs.getStringSet("checked_v2", emptySet()).orEmpty().toSet()) }
    var done by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    val index = coreLessonResume(lines, cursor, passed)
    val line = lines[index]
    val question = remember(snapshot, line) { dictionaryDrillQuestion(snapshot, line.word, line.meaning, line.sentence) }
    val scope = rememberCoroutineScope()
    fun jump(to: Int) {
        attempt++
        cursor = lines[to].word
        prefs.edit().putString("cursor", cursor).apply()
    }
    Column(modifier.fillMaxWidth().testTag("core360_lesson_page"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val checkedCount = lines.count { it.word in passed }
        Text("第 ${index / 12 + 1} 课 · ${index % 12 + 1}/${minOf(12, lines.size - index / 12 * 12)} · 通过 $checkedCount/${lines.size}",
            style = MaterialTheme.typography.labelMedium)
        LinearProgressIndicator(progress = { checkedCount.toFloat() / lines.size }, modifier = Modifier.fillMaxWidth())
        if (lines.size < 360) Text("当前可练 ${lines.size} 词，剩余随 English 词包同步。", style = MaterialTheme.typography.labelSmall)
        when {
            done -> {
                Text("这一轮结束", style = MaterialTheme.typography.headlineSmall)
                Text("已独立通过 $checkedCount 词；看过答案的词没有算作通过。")
                Button(onClick = { done = false; jump(lines.indexOfFirst { it.word !in passed }.coerceAtLeast(0)) }) {
                    Text(if (checkedCount == lines.size) "再练一轮" else "练未通过的词")
                }
            }
            question == null -> {
                Text("这词的练习数据不完整。")
                TextButton(onClick = { if (index < lines.lastIndex) jump(index + 1) else done = true }) { Text("跳过") }
            }
            else -> key(attempt, line.word) {
                WordListeningMeaningDrill(question, Modifier.weight(1f),
                    onBack = if (index > 0) ({ jump(index - 1) }) else null,
                    definitionFor = { drillDefinition(snapshot, it) },
                    onPassed = {
                        if (line.word !in passed) {
                            // Pin the visible word until Next, including on the first unsaved screen.
                            cursor = line.word
                            passed = passed + line.word
                            prefs.edit().putString("cursor", cursor).putStringSet("checked_v2", passed).apply()
                            scope.launch(Dispatchers.IO) { store.recordCore360Practice(line.word) }
                        }
                    },
                ) {
                    if (index < lines.lastIndex) jump(index + 1)
                    else {
                        prefs.edit().remove("cursor").apply()
                        done = true
                    }
                }
            }
        }
    }
}
