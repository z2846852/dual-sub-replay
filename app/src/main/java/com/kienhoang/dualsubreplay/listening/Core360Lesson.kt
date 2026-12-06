package com.kienhoang.dualsubreplay.listening

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.kienhoang.dualsubreplay.ui.rememberWordPronouncer
import kotlinx.coroutines.launch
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
internal fun Core360LessonPage(snapshot: DictionarySnapshot, store: ListeningStore,
                             onLookup: (String) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("core360_sentence_lesson", Context.MODE_PRIVATE) }
    val lines = remember(snapshot) { core360Lines(snapshot) }
    var cursor by remember { mutableStateOf(prefs.getString("cursor", "").orEmpty()) }
    var completed by remember { mutableStateOf(prefs.getStringSet("seen", emptySet()).orEmpty().toSet()) }
    var doneAt by remember { mutableIntStateOf(0) }
    val index = coreLessonResume(lines, cursor, completed)
    val line = lines[index]
    val voice = rememberWordPronouncer()
    val scope = rememberCoroutineScope()
    var reveal by remember(line.word) { mutableStateOf(false) }
    val scroll = rememberScrollState()
    fun jump(to: Int) {
        voice.stop()
        cursor = lines[to].word
        prefs.edit().putString("cursor", cursor).apply()
    }
    LaunchedEffect(line.word) { scroll.scrollTo(0); voice.stop() }
    Column(modifier.fillMaxWidth().testTag("core360_lesson_page"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("360 高频词 · 跟读课", style = MaterialTheme.typography.titleLarge)
        if (lines.size < 360) Text("本机可学 ${lines.size}/360 词；同步 English 后补齐其余词。",
            style = MaterialTheme.typography.labelMedium)
        Text("第 ${index / 12 + 1} 课 · 本课 ${index % 12 + 1}/${minOf(12, lines.size - index / 12 * 12)} · 已练 ${lines.count { it.word in completed }}/360",
            style = MaterialTheme.typography.labelMedium)
        LinearProgressIndicator(progress = { (index + 1f) / lines.size }, modifier = Modifier.fillMaxWidth())
        if (doneAt == lines.size) {
            Text("这一轮练完了", style = MaterialTheme.typography.headlineSmall)
            Button(onClick = { doneAt = 0; jump(0) }) { Text("从第一课重听") }
            return@Column
        }
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(line.word, style = MaterialTheme.typography.labelLarge)
            if (line.sentence != null) {
                Text(line.sentence, style = MaterialTheme.typography.headlineMedium)
                Button(onClick = { voice.speak(line.sentence, "en") }) { Text("听完整句") }
                Text("听一句，跟读一句。不需要改成你自己的句子。", style = MaterialTheme.typography.bodyMedium)
            } else {
                Text(line.word, style = MaterialTheme.typography.headlineMedium)
                Button(onClick = { voice.speak(line.word, "en") }) { Text("听单词") }
                Text("词库没有这词的例句，先听单词再看英英解释。", style = MaterialTheme.typography.bodyMedium)
            }
            TextButton(onClick = { reveal = !reveal }) { Text(if (reveal) "收起英英解释" else "没听懂？看英英解释") }
            if (reveal) {
                var selected by remember(line.word) { mutableStateOf("") }
                DictionaryLinkedText(line.meaning) { selected = it }
                if (selected.isNotBlank()) TextButton(onClick = { voice.stop(); onLookup(selected) }) { Text("查 ${selected} ↗") }
            }
            voice.message?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = { jump(index - 1) }, enabled = index > 0) { Text("上一词") }
            Button(onClick = {
                if (line.word !in completed) {
                    completed = completed + line.word
                    prefs.edit().putStringSet("seen", completed).apply()
                }
                scope.launch(Dispatchers.IO) { store.recordCore360Practice(line.word) }
                if (index < lines.lastIndex) jump(index + 1)
                else {
                    voice.stop()
                    cursor = ""
                    prefs.edit().remove("cursor").apply()
                    doneAt = lines.size
                }
            }, modifier = Modifier.testTag("core360_lesson_next")) { Text("跟读完 · 下一词") }
        }
    }
}
