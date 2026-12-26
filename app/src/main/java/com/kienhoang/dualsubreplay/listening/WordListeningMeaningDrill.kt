package com.kienhoang.dualsubreplay.listening

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextLayoutResult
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.kienhoang.dualsubreplay.ui.rememberWordPronouncer
import com.kienhoang.dualsubreplay.translation.GoogleWebTranslator
import kotlinx.coroutines.CancellationException
import java.io.File
import java.util.Locale
import kotlin.random.Random

private val lookupToken = Regex("[A-Za-z]+(?:['’][A-Za-z]+)*")

internal fun drillWordAt(text: String, offset: Int): String? {
    if (offset !in text.indices) return null
    return lookupToken.findAll(text).firstOrNull { offset in it.range }?.value
}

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
    val correctCount get() = if (selected != null) 1 else 0
    val wrongCount get() = wrong.size
    fun resetChoices(): WordDrillState = copy(revealed = false, wrong = emptySet(), selected = null)
    fun input(question: WordListeningQuestion, value: String, audioPlayed: Boolean = true): WordDrillState =
        if (recalled || revealed || !audioPlayed || !wordDrillMatch(question.word, value)) this else copy(recalled = true)
    fun choose(question: WordListeningQuestion, choice: String): WordDrillState =
        if (!canChoose || choice !in question.options || choice in wrong) this
        else if (choice == question.meaning) copy(selected = choice)
        else copy(wrong = wrong + choice)
}

/** Saved answer screen; navigation itself must never create a new answer or auto-advance. */
internal data class WordDrillAttempt(val typed: String = "", val state: WordDrillState = WordDrillState()) {
    fun encode(question: WordListeningQuestion? = null): String = org.json.JSONObject()
        .put("typed", typed).put("recalled", state.recalled).put("revealed", state.revealed)
        .put("wrong", org.json.JSONArray(state.wrong.toList())).put("selected", state.selected ?: "")
        .apply { if (question != null) put("question", org.json.JSONObject()
            .put("word", question.word).put("meaning", question.meaning)
            .put("sentence", question.sentence ?: org.json.JSONObject.NULL)
            .put("options", org.json.JSONArray(question.options))) }
        .toString()

    companion object {
        fun restoreQuestion(raw: String?, word: String): WordListeningQuestion? = runCatching {
            val q = org.json.JSONObject(raw ?: "").getJSONObject("question")
            val options = q.getJSONArray("options")
            val choices = (0 until options.length()).map { options.getString(it) }
            val meaning = q.getString("meaning")
            require(q.getString("word") == word && choices.size == 4 && choices.distinct().size == 4 &&
                choices.all { it.isNotBlank() } && meaning in choices)
            WordListeningQuestion(word, meaning, q.optString("sentence").takeIf { !q.isNull("sentence") }, choices)
        }.getOrNull()

        fun decode(raw: String?, question: WordListeningQuestion): WordDrillAttempt {
            if (raw.isNullOrBlank()) return WordDrillAttempt()
            return runCatching {
                val j = org.json.JSONObject(raw)
                val typed = j.optString("typed").take(240)
                val recalled = j.optBoolean("recalled") && wordDrillMatch(question.word, typed)
                val wrongArray = j.optJSONArray("wrong")
                val wrong = (0 until (wrongArray?.length() ?: 0)).mapNotNull { wrongArray?.optString(it) }
                    .filter { it in question.options && it != question.meaning }.toSet()
                val selected = j.optString("selected").takeIf { recalled && it == question.meaning && it in question.options }
                WordDrillAttempt(typed, WordDrillState(recalled, j.optBoolean("revealed"), if (recalled) wrong else emptySet(), selected))
            }.getOrDefault(WordDrillAttempt())
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun WordListeningMeaningDrill(
    question: WordListeningQuestion,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    definitionFor: (String) -> String?,
    onPassed: () -> Unit = {},
    playReference: ((String, (Boolean) -> Unit) -> Unit)? = null,
    savedAttempt: WordDrillAttempt? = null,
    onAttemptChanged: ((WordDrillAttempt) -> Unit)? = null,
    onLookupWord: ((String) -> Unit)? = null,
    historyReadOnly: Boolean = false,
    nextLabel: String = "继续",
    afterCard: @Composable () -> Unit = {},
    answerChinese: Map<String, String>? = null,
    onNext: () -> Unit,
) {
    val voice = rememberWordPronouncer()
    var state by remember(question) { mutableStateOf(savedAttempt?.state ?: WordDrillState()) }
    var message by remember(question) { mutableStateOf("") }
    var typed by remember(question) { mutableStateOf(savedAttempt?.typed.orEmpty()) }
    var shouldAdvance by remember(question) { mutableStateOf(false) }
    // Preserve existing answer history. New spellings unlock choices only after actual playback.
    // The learner may type while listening; a failed/restarted playback does not erase the draft.
    var audioPlayed by remember(question) { mutableStateOf(state.recalled) }
    var playRequest by remember(question) { mutableIntStateOf(0) }
    val currentQuestion by rememberUpdatedState(question)
    val activeRequestScope = remember(question) { java.util.concurrent.atomic.AtomicBoolean(true) }
    DisposableEffect(activeRequestScope) {
        onDispose { activeRequestScope.set(false) }
    }
    // Chinese explanations are only available once the answer is final; resetting hides them again.
    val showChinese = answerChinese != null && state.canAdvance
    val context = LocalContext.current
    val translator = remember(context, answerChinese != null) {
        if (answerChinese == null) null else GoogleWebTranslator(File(context.cacheDir, "core360-answer-translations"))
    }
    var fetchedChinese by remember(question) { mutableStateOf(emptyMap<String, String>()) }
    var translationLoading by remember(question) { mutableStateOf(false) }
    var translationRetry by remember(question) { mutableIntStateOf(0) }
    val chinese = answerChinese.orEmpty() + fetchedChinese
    LaunchedEffect(question, showChinese, translationRetry, translator) {
        if (!showChinese || translator == null) return@LaunchedEffect
        val missing = question.options.filter { chinese[it].isNullOrBlank() }
        if (missing.isEmpty()) return@LaunchedEffect
        translationLoading = true
        try {
            for (choice in missing) {
                val cached = translator.cachedTranslation("en", "zh", choice)
                if (!cached.isNullOrBlank()) fetchedChinese = fetchedChinese + (choice to cached)
            }
            val remaining = missing.filter { fetchedChinese[it].isNullOrBlank() }
            if (remaining.isNotEmpty()) {
                val translations = translator.translateAll("en", "zh", remaining)
                fetchedChinese = fetchedChinese + remaining.zip(translations).mapNotNull { (choice, value) ->
                    value?.takeIf { it.isNotBlank() }?.let { choice to it }
                }.toMap()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Keep English and any successfully cached Chinese; the learner can retry.
        } finally {
            translationLoading = false
        }
    }
    val keepHistory = onAttemptChanged != null
    fun saveAttempt() { onAttemptChanged?.invoke(WordDrillAttempt(typed, state)) }
    var lookupPath by remember(question) { mutableStateOf(emptyList<String>()) }
    fun lookupWord(word: String) {
        shouldAdvance = false
        playRequest++
        voice.stop()
        if (onLookupWord != null) onLookupWord(word) else lookupPath = listOf(word)
    }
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
    val correctColor = if (MaterialTheme.colorScheme.background.luminance() < .45f) Color(0xFF83E5A4) else Color(0xFF186C3C)
    fun hideKeyboard() {
        focus.clearFocus()
        keyboard?.hide()
    }
    fun acceptTypedAfterListening() {
        val updated = state.input(question, typed, audioPlayed = audioPlayed)
        if (updated.recalled && !state.recalled) {
            state = updated
            hideKeyboard()
        }
        saveAttempt()
    }
    fun listen() {
        message = ""
        val request = ++playRequest
        val completed: (Boolean) -> Unit = { ok ->
            if (activeRequestScope.get() && request == playRequest && currentQuestion == question) {
                if (!ok) {
                    message = "音频没播出来，点「重听」再试；已输入的文字会保留。"
                } else {
                    audioPlayed = true
                    // Commit a matching pending draft if the learner finished typing during playback.
                    // A mere replay or an unmodified historical screen must not create a new answer.
                    if (!state.recalled && !state.revealed && wordDrillMatch(question.word, typed)) acceptTypedAfterListening()
                }
            }
        }
        if (playReference != null) playReference(question.word, completed)
        else voice.speak(question.word, "en", completed)
    }
    LaunchedEffect(question) {
        scroll.scrollTo(0)
        if (!state.recalled && !state.revealed) {
            listen()
            withFrameNanos { }
            if (!state.recalled && !state.revealed) {
                answerFocus.requestFocus()
                keyboard?.show()
            }
        }
    }
    PracticeAdvanceAfterFeedback(question, shouldAdvance) {
        shouldAdvance = false
        voice.stop()
        onNext()
    }
    Column(modifier.fillMaxWidth().imePadding().testTag("word_drill_scroll").verticalScroll(scroll),
        verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(if (state.selected != null) "词义正确" else if (state.recalled || state.revealed) "选英文释义" else "听音，输入单词",
                Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = ::listen, enabled = !shouldAdvance,
                modifier = Modifier.testTag("word_drill_listen")) { Text("重听") }
        }
        PracticeRecallInput(
            value = if (state.revealed) question.word else typed,
            onValueChange = { value ->
                val bounded = value.take(240)
                typed = bounded
                acceptTypedAfterListening()
            },
            singleLine = true, readOnly = state.recalled || state.revealed,
            modifier = Modifier.fillMaxWidth().focusRequester(answerFocus).testTag("word_drill_input"),
            placeholder = "输入听到的词",
            matched = state.recalled && !state.revealed, matchedStroke = correctColor,
            onDone = ::hideKeyboard,
            trailingIcon = { if (state.recalled && !state.revealed) Text("✓", color = correctColor) },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false, keyboardType = KeyboardType.Text, imeAction = ImeAction.Done),
        )
        if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodySmall)
        val source = voice.sourceName
        if (message.isBlank() && source != null)
            Text(source, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        else if (message.isBlank() && !audioPlayed && !state.recalled && !state.revealed)
            Text("等待音频播放完成后核对拼写。", style = MaterialTheme.typography.labelSmall)
        if (state.recalled || state.revealed) {
            if (onLookupWord != null) Text("轻点选答案 · 长按英文查词",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            question.options.forEachIndexed { index, choice ->
                val right = choice == question.meaning && (state.selected != null || state.revealed)
                val wrong = choice in state.wrong
                fun choose() {
                    val updated = state.choose(question, choice)
                    val justPassed = updated.passed && !state.passed
                    state = updated
                    saveAttempt()
                    shouldAdvance = updated.advanceAutomatically
                    if (justPassed) onPassed()
                }
                val choiceBorder = if (right) BorderStroke(2.dp, correctColor) else if (wrong)
                    BorderStroke(2.dp, MaterialTheme.colorScheme.error) else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                if (onLookupWord == null) {
                    OutlinedButton(onClick = ::choose, enabled = state.canChoose && !wrong,
                        border = choiceBorder, modifier = Modifier.fillMaxWidth().testTag("word_drill_option_$index")) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(listOf("A", "B", "C", "D")[index], color = if (right) correctColor else Color.Unspecified)
                            Column(Modifier.weight(1f)) {
                                Text(choice, color = if (right) correctColor else Color.Unspecified)
                                if (showChinese) Text(chinese[choice] ?: if (translationLoading) "中文释义加载中…" else "中文释义暂不可用",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (right || wrong) Text(if (right) "✓" else "×", color = if (right) correctColor else MaterialTheme.colorScheme.error)
                        }
                    }
                } else {
                    val canAnswer = state.canChoose && !wrong && !historyReadOnly
                    val currentTap by rememberUpdatedState { if (canAnswer) choose() }
                    val currentLookup by rememberUpdatedState<(String) -> Unit>(::lookupWord)
                    var layout by remember(choice) { mutableStateOf<TextLayoutResult?>(null) }
                    val tint = when {
                        right -> correctColor
                        wrong -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.onSurface
                    }
                    Surface(
                        Modifier.fillMaxWidth().testTag("word_drill_option_$index")
                            .combinedClickable(onClick = { currentTap() }, onLongClickLabel = "查词",
                                onLongClick = { lookupToken.find(choice)?.value?.let(currentLookup) }),
                        shape = MaterialTheme.shapes.small, border = choiceBorder,
                        color = if (right || wrong) tint.copy(alpha = .08f) else MaterialTheme.colorScheme.surface
                    ) {
                        Row(Modifier.heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(listOf("A", "B", "C", "D")[index], color = tint, style = MaterialTheme.typography.labelLarge)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(choice, color = tint, style = MaterialTheme.typography.bodyLarge,
                                    modifier = Modifier.fillMaxWidth().pointerInput(choice) {
                                        detectTapGestures(onTap = { currentTap() }, onLongPress = { pos ->
                                            val offset = layout?.getOffsetForPosition(pos)
                                            offset?.let { drillWordAt(choice, it.coerceAtMost(choice.lastIndex)) }?.let(currentLookup)
                                        })
                                    }, onTextLayout = { layout = it })
                                if (showChinese) Text(chinese[choice] ?: if (translationLoading) "中文释义加载中…" else "中文释义暂不可用",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (right || wrong) Text(if (right) "✓" else "×", color = tint)
                        }
                    }
                }
            }
            if (showChinese && !translationLoading && question.options.any { chinese[it].isNullOrBlank() }) {
                TextButton(onClick = { translationRetry++ }) { Text("重试中文释义") }
            }
            if (state.wrong.isNotEmpty() && !state.canAdvance) Text("这项不对，再选一次。", style = MaterialTheme.typography.bodySmall)
            if (keepHistory) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("本次词义：正确 ${state.correctCount} · 错误 ${state.wrongCount}",
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.weight(1f).testTag("word_drill_counts"))
                    if (!historyReadOnly) TextButton(enabled = state.canAdvance || state.wrong.isNotEmpty(), onClick = {
                        shouldAdvance = false
                        state = state.resetChoices()
                        saveAttempt()
                    }, modifier = Modifier.testTag("word_drill_reset_choices")) { Text("重置选项") }
                }
            }
            if (!shouldAdvance) {
                question.sentence?.let {
                    if (onLookupWord != null) DictionaryLinkedText(it, ::lookupWord) else Text(it, style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = { voice.speak(it, "en") }) { Text("听例句") }
                }
            }
            if (state.revealed) {
                Text("看答案不计入独立通过。", style = MaterialTheme.typography.labelLarge)
                DictionaryLinkedText(question.meaning, ::lookupWord)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            if (onBack != null) TextButton(enabled = keepHistory || !shouldAdvance, onClick = { shouldAdvance = false; playRequest++; voice.stop(); onBack() }, modifier = Modifier.testTag("word_drill_back")) { Text("上一词") }
            if (!state.canAdvance) TextButton(onClick = {
                playRequest++; voice.stop()
                state = state.copy(revealed = true); saveAttempt(); hideKeyboard()
            }, modifier = Modifier.testTag("word_drill_reveal")) { Text("看答案") }
            else if (state.revealed || keepHistory) Button(onClick = { shouldAdvance = false; playRequest++; voice.stop(); onNext() }, modifier = Modifier.testTag("word_drill_next")) {
                Text(nextLabel)
            }
        }
        afterCard()
    }
}
