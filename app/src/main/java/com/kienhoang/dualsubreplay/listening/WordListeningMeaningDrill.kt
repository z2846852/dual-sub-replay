package com.kienhoang.dualsubreplay.listening

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.kienhoang.dualsubreplay.ui.rememberWordPronouncer
import java.util.Locale
import kotlin.random.Random

internal data class WordListeningQuestion(
    val word: String, val meaning: String, val sentence: String?,
    val options: List<String>,
)

internal fun wordListeningQuestion(
    word: String, meaning: String, sentence: String?, definitions: Sequence<String>,
): WordListeningQuestion? {
    val answer = meaning.trim()
    if (answer.isBlank()) return null
    fun key(s: String) = s.trim().lowercase(Locale.ROOT).trimEnd('.', '!', '?')
    val alternatives = definitions.map(String::trim)
        .filter { it.isNotBlank() && key(it) != key(answer) }
        .distinctBy(::key).take(3).toList()
    if (alternatives.size != 3) return null
    return WordListeningQuestion(word, answer, sentence, (alternatives + answer).shuffled(Random(word.hashCode())))
}

internal fun dictionaryDrillQuestion(
    snapshot: DictionarySnapshot, word: String, meaning: String, sentence: String?,
): WordListeningQuestion? {
    val pos = snapshot.lookup(word).firstOrNull()?.pos
    val seed = Random(word.hashCode())
    val samePos = snapshot.entries.asSequence().filter { it.word != word && it.pos == pos }
        .flatMap { it.senses.asSequence() }.map { it.definition }.filter { it.length in 8..125 }
        .take(75).toList().shuffled(seed)
    val starter = coreStarterLines.filterNot { it.word == word }.shuffled(seed).map { it.meaning }
    return wordListeningQuestion(word, meaning, sentence, (samePos + starter).asSequence())
}

internal fun drillDefinition(snapshot: DictionarySnapshot, word: String): String? =
    snapshot.lookup(word).firstOrNull()?.senses?.firstOrNull()?.definition
        ?: coreStarterLines.firstOrNull { it.word == dictionaryWord(word) }?.meaning

/** Exact recognized words, not an acoustic pronunciation score. */
internal fun wordDrillMatch(word: String, heard: String): Boolean {
    fun clean(s: String) = s.lowercase(Locale.ROOT).replace('’', '\'')
        .trim().trim('.', ',', '!', '?', '"', '“', '”').trim().replace(Regex("\\s+"), " ")
    return clean(word).isNotBlank() && clean(word) == clean(heard)
}

/** A wrong answer or a revealed answer never records an independent pass. */
internal data class WordDrillState(
    val listened: Boolean = false, val recalled: Boolean = false, val revealed: Boolean = false,
    val wrong: Set<String> = emptySet(), val selected: String? = null,
) {
    val canChoose get() = listened && (recalled || revealed) && selected == null
    val canAdvance get() = selected != null || revealed
    val passed get() = recalled && !revealed && wrong.isEmpty() && selected != null
    fun choose(question: WordListeningQuestion, choice: String): WordDrillState =
        if (!canChoose || choice !in question.options) this
        else if (choice == question.meaning) copy(selected = choice)
        else copy(wrong = wrong + choice)
}

@Composable
internal fun WordListeningMeaningDrill(
    question: WordListeningQuestion,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    definitionFor: (String) -> String?,
    onPassed: () -> Unit = {},
    onNext: () -> Unit,
) {
    val voice = rememberWordPronouncer()
    var state by remember(question) { mutableStateOf(WordDrillState()) }
    var message by remember(question) { mutableStateOf("") }
    var typed by remember(question) { mutableStateOf("") }
    var showType by remember(question) { mutableStateOf(false) }
    var pending by remember { mutableStateOf<WordListeningQuestion?>(null) }
    var lookupPath by remember(question) { mutableStateOf(emptyList<String>()) }
    val lookup = lookupPath.lastOrNull()
    if (lookup != null) {
        val definition = definitionFor(lookup)
        AlertDialog(onDismissRequest = { lookupPath = emptyList() }, title = { Text(lookup) }, text = {
            Column(Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState())) {
                if (definition == null) Text("离线词库中暂未找到这个词。")
                else DictionaryLinkedText(definition) {
                    if (it !in lookupPath && lookupPath.size < 10) lookupPath = lookupPath + it
                }
            }
        }, confirmButton = { TextButton(onClick = { lookupPath = emptyList() }) { Text("回到练习") } },
            dismissButton = {
                if (lookupPath.size > 1) TextButton(onClick = { lookupPath = lookupPath.dropLast(1) }) { Text("上一层") }
            })
    }
    val scroll = rememberScrollState()
    LaunchedEffect(question) { pending = null; voice.stop(); scroll.scrollTo(0) }
    fun check(heard: String, spoken: Boolean) {
        if (!state.listened || state.revealed || state.recalled) return
        val matched = wordDrillMatch(question.word, heard)
        if (matched) state = state.copy(recalled = true)
        message = if (matched) (if (spoken) "识别匹配：$heard" else "拼写正确")
            else if (spoken) "识别为 ${heard.take(80)}，和目标词不匹配。可以重试。"
            else "拼写不匹配，再听一次试试。"
    }
    val recognition = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val target = pending
        pending = null
        if (target == question) {
            val heard = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (result.resultCode == Activity.RESULT_OK && !heard.isNullOrBlank()) check(heard, true)
            else message = "没有收到识别结果，可以重试或改用拼写。"
        }
    }
    fun listen() {
        message = ""
        voice.speak(question.word, "en") { ok ->
            if (ok) state = state.copy(listened = true)
            else if (!state.listened) message = "音频未播放成功。可重试，或看答案后跳过。"
        }
    }
    fun speak() {
        voice.stop()
        pending = question
        try {
            recognition.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                .putExtra(RecognizerIntent.EXTRA_PROMPT, "Say the word you heard"))
        } catch (_: Exception) {
            pending = null
            showType = true
            message = "手机没有可用的语音识别，可以改用拼写。"
        }
    }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(when {
                state.selected != null -> "核对结果"
                state.recalled || state.revealed -> "3 · 选英文释义"
                state.listened -> "2 · 复述你听到的词"
                else -> "1 · 先听单词"
            }, style = MaterialTheme.typography.headlineSmall)
            Button(onClick = ::listen, enabled = pending == null, modifier = Modifier.testTag("word_drill_listen")) {
                Text(if (state.listened) "再听一遍" else "播放单词")
            }
            if (state.listened && !state.recalled && !state.revealed) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(onClick = ::speak, enabled = pending == null, modifier = Modifier.testTag("word_drill_speak")) { Text("开口复述") }
                    TextButton(onClick = { showType = !showType }, enabled = pending == null) { Text("用拼写核对") }
                }
                if (showType) {
                    OutlinedTextField(value = typed, onValueChange = { typed = it }, singleLine = true,
                        modifier = Modifier.fillMaxWidth(), label = { Text("输入听到的词") })
                    TextButton(onClick = { check(typed, false) }, enabled = typed.isNotBlank()) { Text("核对拼写") }
                }
            }
            if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodySmall)
            if (state.recalled || state.revealed) {
                ElevatedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(question.word, style = MaterialTheme.typography.headlineMedium)
                        question.sentence?.let {
                            Text(it, style = MaterialTheme.typography.bodyLarge)
                            TextButton(onClick = { voice.speak(it, "en") }) { Text("听例句") }
                        }
                    }
                }
                question.options.forEachIndexed { index, choice ->
                    val right = choice == question.meaning && (state.selected != null || state.revealed)
                    val wrong = choice in state.wrong
                    OutlinedButton(onClick = {
                        val updated = state.choose(question, choice)
                        val justPassed = updated.passed && !state.passed
                        state = updated
                        if (justPassed) onPassed()
                    },
                        enabled = state.canChoose && !wrong && !state.revealed,
                        modifier = Modifier.fillMaxWidth().testTag("word_drill_option_$index")) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(listOf("A", "B", "C", "D")[index])
                            Text(choice, Modifier.weight(1f))
                            if (right || wrong) Text(if (right) "✓" else "×")
                        }
                    }
                }
                if (state.wrong.isNotEmpty() && state.selected == null && !state.revealed) Text("这项不对，再选一次。")
                if (state.selected != null || state.revealed) {
                    Text(if (state.passed) "单词和词义都核对通过。" else "已订正，不计入独立通过。",
                        style = MaterialTheme.typography.labelLarge)
                    DictionaryLinkedText(question.meaning) { word -> voice.stop(); lookupPath = listOf(word) }
                }
            }
            voice.message?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            if (onBack != null) TextButton(enabled = pending == null, onClick = { voice.stop(); onBack() }) { Text("上一词") }
            if (!state.canAdvance) TextButton(enabled = pending == null, onClick = {
                state = state.copy(revealed = true); message = ""
            }) { Text("看答案") }
            else Button(onClick = { voice.stop(); onNext() }, modifier = Modifier.testTag("word_drill_next")) {
                Text(if (state.passed) "下一词" else "继续")
            }
        }
    }
}
