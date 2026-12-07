package com.kienhoang.dualsubreplay.listening

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.kienhoang.dualsubreplay.ui.rememberWordPronouncer
import java.util.Locale
import kotlin.random.Random
import kotlinx.coroutines.delay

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

/** Accept the exact spelling despite punctuation, or a whole keyword in dictated text. */
internal fun wordDrillMatch(word: String, input: String): Boolean {
    val target = ListeningRecallCheck.spellingParts(word)
    val parts = ListeningRecallCheck.spellingParts(input)
    fun compact(tokens: List<String>) = tokens.joinToString("").filter { it.isLetterOrDigit() }
    return target.isNotEmpty() && (
        compact(target) == compact(parts) ||
            parts.windowed(target.size).any { it == target }
    )
}

/** Listening and typing can overlap. Only a correct meaning advances automatically. */
internal data class WordDrillState(
    val recalled: Boolean = false, val revealed: Boolean = false,
    val wrong: Set<String> = emptySet(), val selected: String? = null,
) {
    val canChoose get() = recalled && !revealed && selected == null
    val canAdvance get() = selected != null || revealed
    val advanceAutomatically get() = selected != null && !revealed
    val passed get() = advanceAutomatically && wrong.isEmpty()
    fun input(question: WordListeningQuestion, value: String): WordDrillState =
        if (recalled || revealed || !wordDrillMatch(question.word, value)) this else copy(recalled = true)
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
    playReference: ((String, (Boolean) -> Unit) -> Unit)? = null,
    onNext: () -> Unit,
) {
    val voice = rememberWordPronouncer()
    var state by remember(question) { mutableStateOf(WordDrillState()) }
    var message by remember(question) { mutableStateOf("") }
    var typed by remember(question) { mutableStateOf("") }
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
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val answerFocus = remember(question) { FocusRequester() }
    val advance by rememberUpdatedState(onNext)
    val correctColor = if (MaterialTheme.colorScheme.background.luminance() < .45f) Color(0xFF83E5A4) else Color(0xFF186C3C)
    fun listen() {
        message = ""
        val completed: (Boolean) -> Unit = { ok ->
            if (!ok) message = "音频没播出来，点「重听」再试。"
        }
        if (playReference != null) playReference(question.word, completed)
        else voice.speak(question.word, "en", completed)
    }
    fun hideKeyboard() {
        focus.clearFocus()
        keyboard?.hide()
    }
    LaunchedEffect(question) {
        listen()
        scroll.scrollTo(0)
        withFrameNanos { }
        answerFocus.requestFocus()
        keyboard?.show()
    }
    LaunchedEffect(question, state.advanceAutomatically) {
        if (state.advanceAutomatically) {
            delay(RECALL_CORRECT_FEEDBACK_MS)
            voice.stop()
            advance()
        }
    }
    Column(modifier.fillMaxWidth().imePadding(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(if (state.selected != null) "词义正确" else if (state.recalled || state.revealed) "选英文释义" else "听音，输入单词",
                    Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = ::listen, enabled = !state.advanceAutomatically,
                    modifier = Modifier.testTag("word_drill_listen")) { Text("重听") }
            }
            OutlinedTextField(
                value = if (state.revealed) question.word else typed,
                onValueChange = { value ->
                    val bounded = value.take(240)
                    typed = bounded
                    val updated = state.input(question, bounded)
                    if (updated.recalled && !state.recalled) {
                        state = updated
                        hideKeyboard()
                    }
                },
                singleLine = true, readOnly = state.recalled || state.revealed,
                modifier = Modifier.fillMaxWidth().focusRequester(answerFocus).testTag("word_drill_input"),
                placeholder = { Text("输入听到的词") },
                trailingIcon = { if (state.recalled && !state.revealed) Text("✓", color = correctColor) },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false, keyboardType = KeyboardType.Text),
                colors = recallAnswerColors(state.recalled && !state.revealed, matchedStroke = correctColor),
            )
            if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodySmall)
            if (state.recalled || state.revealed) {
                question.options.forEachIndexed { index, choice ->
                    val right = choice == question.meaning && (state.selected != null || state.revealed)
                    val wrong = choice in state.wrong
                    OutlinedButton(onClick = {
                        val updated = state.choose(question, choice)
                        val justPassed = updated.passed && !state.passed
                        state = updated
                        if (justPassed) onPassed()
                    },
                        enabled = state.canChoose && !wrong,
                        border = if (right) BorderStroke(2.dp, correctColor) else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth().testTag("word_drill_option_$index")) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(listOf("A", "B", "C", "D")[index], color = if (right) correctColor else Color.Unspecified)
                            Text(choice, Modifier.weight(1f), color = if (right) correctColor else Color.Unspecified)
                            if (right || wrong) Text(if (right) "✓" else "×", color = if (right) correctColor else MaterialTheme.colorScheme.error)
                        }
                    }
                }
                if (state.wrong.isNotEmpty() && !state.canAdvance) Text("这项不对，再选一次。", style = MaterialTheme.typography.bodySmall)
                if (!state.advanceAutomatically) {
                    question.sentence?.let {
                        Text(it, style = MaterialTheme.typography.bodyMedium)
                        TextButton(onClick = { voice.speak(it, "en") }) { Text("听例句") }
                    }
                }
                if (state.revealed) {
                    Text("看答案不计入独立通过。", style = MaterialTheme.typography.labelLarge)
                    DictionaryLinkedText(question.meaning) { word -> voice.stop(); lookupPath = listOf(word) }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            if (onBack != null) TextButton(enabled = !state.advanceAutomatically, onClick = { voice.stop(); onBack() }) { Text("上一词") }
            if (!state.canAdvance) TextButton(onClick = {
                state = state.copy(revealed = true); hideKeyboard()
            }) { Text("看答案") }
            else if (state.revealed) Button(onClick = { voice.stop(); onNext() }, modifier = Modifier.testTag("word_drill_next")) {
                Text("继续")
            }
        }
    }
}
