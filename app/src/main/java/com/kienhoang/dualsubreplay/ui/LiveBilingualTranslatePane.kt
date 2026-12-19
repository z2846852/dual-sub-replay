package com.kienhoang.dualsubreplay.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kienhoang.dualsubreplay.translation.GoogleWebTranslator
import com.kienhoang.dualsubreplay.translation.OnDeviceTranslator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope

internal const val LIVE_QUERY_LIMIT = 5_800
internal const val LIVE_EDITOR_HIGH_WATER = 7_000
internal const val LIVE_EDITOR_TAIL = 5_800
private const val LIVE_INPUT_IDLE_MS = 550L
private const val LIVE_INPUT_PULSE_MS = 1_800L
private const val LIVE_TRIM_IDLE_MS = 1_500L

// Seek a nearby word/sentence boundary when possible, without dropping an entire long utterance.
internal fun liveTranslationTailStart(text: String, maxUnits: Int): Int {
    require(maxUnits >= 2)
    if (text.length <= maxUnits) return 0
    val start = text.length - maxUnits
    val boundaryEnd = (start + 80).coerceAtMost(text.lastIndex)
    val boundary = (start..boundaryEnd).firstOrNull { index ->
        text[index].isWhitespace() || text[index] in "。！？；"
    }
    if (boundary != null) return boundary + 1
    return if (Character.isLowSurrogate(text[start]) && Character.isHighSurrogate(text[start - 1])) start + 1 else start
}

internal fun trimLiveTranslationEditor(value: TextFieldValue): TextFieldValue {
    // An active selection, cursor in older text, or uncommitted IME composition always wins.
    if (
        value.text.length <= LIVE_EDITOR_HIGH_WATER ||
        value.composition != null ||
        value.selection != TextRange(value.text.length)
    ) return value
    val tail = value.text.substring(liveTranslationTailStart(value.text, LIVE_EDITOR_TAIL))
    return TextFieldValue(tail, TextRange(tail.length))
}

private val LiveDraftSaver = listSaver<TextFieldValue, Any>(
    save = { value ->
        val offset = liveTranslationTailStart(value.text, LIVE_EDITOR_HIGH_WATER)
        listOf(value.text.substring(offset), (value.selection.start - offset).coerceAtLeast(0),
            (value.selection.end - offset).coerceAtLeast(0))
    },
    restore = { saved -> TextFieldValue(saved[0] as String, TextRange(saved[1] as Int, saved[2] as Int)) },
)

/** Keep earlier chunks reusable as the dictation grows; only the active tail changes. */
internal fun liveTranslationSegments(text: String, maxUnits: Int = 640): List<String> = buildList {
    require(maxUnits >= 8)
    var start = 0
    while (start < text.length) {
        val limit = (start + maxUnits).coerceAtMost(text.length)
        var end = limit
        if (limit < text.length) {
            val startSeeking = (limit - (maxUnits / 3)).coerceAtLeast(start + 1)
            val sentenceEnd = (limit - 1 downTo startSeeking).firstOrNull { text[it] in "\n。！？，；.!?;" }
            val wordEnd = (limit - 1 downTo startSeeking).firstOrNull { text[it].isWhitespace() }
            end = (sentenceEnd ?: wordEnd)?.plus(1) ?: limit
            if (Character.isLowSurrogate(text[end]) && Character.isHighSurrogate(text[end - 1])) end--
        }
        val next = text.substring(start, end).trim()
        if (next.isNotEmpty()) add(next)
        start = end
    }
}

private fun joinedLiveTranslation(replies: List<SelectedTranslation>, complete: Boolean): SelectedTranslation {
    val actualLabels = replies.map(SelectedTranslation::label).filter { it != "原文" }.distinct()
    val label = when (actualLabels.size) {
        0 -> "原文"
        1 -> actualLabels.single()
        else -> actualLabels.joinToString(" / ")
    }
    val joined = replies.asReversed().joinToString("\n\n", transform = SelectedTranslation::text)
    return SelectedTranslation(if (complete) joined else "…\n\n$joined", label)
}

private enum class LiveTargetStatus { IDLE, UPDATING, READY, FAILED }

private data class LiveTargetResult(
    val translation: SelectedTranslation? = null,
    val status: LiveTargetStatus = LiveTargetStatus.IDLE,
)

private data class LiveInputSnapshot(val revision: Int, val text: String)

@Composable
internal fun LiveBilingualTranslatePane(
    choice: String,
    modifier: Modifier = Modifier,
    translateForTest: (suspend (String, String) -> SelectedTranslation)? = null,
) {
    val context = LocalContext.current.applicationContext
    val clipboard = LocalClipboardManager.current
    // A rolling voice draft is not a subtitle cache. Keep translations in memory only.
    val google = remember { GoogleWebTranslator(retryDelaysMs = emptyList()) }
    val local = remember { OnDeviceTranslator() }
    var draft by rememberSaveable(stateSaver = LiveDraftSaver) { mutableStateOf(TextFieldValue()) }
    var trimmed by rememberSaveable { mutableStateOf(false) }
    var editorFocused by remember { mutableStateOf(false) }
    var committed by remember { mutableStateOf(draft.text) }
    var inputRevision by remember { mutableIntStateOf(0) }
    var queued by remember { mutableStateOf(LiveInputSnapshot(-1, "")) }
    var english by remember(choice) { mutableStateOf(LiveTargetResult()) }
    var chinese by remember(choice) { mutableStateOf(LiveTargetResult()) }
    var retry by remember { mutableIntStateOf(0) }
    var copied by remember { mutableStateOf(false) }
    // Provider-specific, bounded memory. A long dictation does not resend the settled blocks.
    val segmentMemory = remember(choice) { linkedMapOf<Pair<String, String>, SelectedTranslation>() }
    val draftText = draft.text
    val isBlank = draftText.isBlank()
    fun acceptDraft(value: TextFieldValue) {
        draft = value
        if (value.composition == null && value.text != committed) {
            if (!value.text.startsWith(committed)) inputRevision++
            committed = value.text
            if (committed.isBlank()) {
                english = LiveTargetResult()
                chinese = LiveTargetResult()
                segmentMemory.clear()
            }
        }
    }
    fun queueCommittedText() {
        val value = committed
        queued = LiveInputSnapshot(
            inputRevision, value.substring(liveTranslationTailStart(value, LIVE_QUERY_LIMIT)).trim(),
        )
    }
    fun updateResult(language: String, result: LiveTargetResult) {
        if (language == "en") english = result else chinese = result
    }
    fun copyResult(text: String) {
        clipboard.setText(AnnotatedString(text))
        copied = true
    }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1_300)
            copied = false
        }
    }
    LaunchedEffect(draft, editorFocused) {
        // Voice keyboards may commit partial phrases without active composition, and floating
        // keyboards may report no insets at all. Never rewrite an active editor underneath them.
        if (editorFocused ||
            draft.text.length <= LIVE_EDITOR_HIGH_WATER || draft.composition != null ||
            draft.selection != TextRange(draft.text.length)
        ) return@LaunchedEffect
        delay(LIVE_TRIM_IDLE_MS)
        val compact = trimLiveTranslationEditor(draft)
        if (compact != draft) {
            draft = compact
            committed = compact.text
            trimmed = true
        }
    }

    // Wait briefly on ordinary keystrokes but also take periodic committed snapshots for
    // continuous dictation. Never send the IME preedit string (e.g. unconfirmed pinyin).
    LaunchedEffect(committed, inputRevision) {
        if (committed.isNotBlank()) delay(LIVE_INPUT_IDLE_MS)
        queueCommittedText()
    }
    LaunchedEffect(Unit) {
        snapshotFlow { committed }.filter { it.isNotBlank() }.conflate().collect {
            delay(LIVE_INPUT_PULSE_MS)
            if (draft.composition == null) queueCommittedText()
        }
    }

    // Allow the currently running request to finish when more words append; only keep the newest
    // waiting snapshot. Edits/deletion invalidate the old thread entirely. The two targets
    // finish independently, so a slow English reply cannot hide a good Chinese one.
    LaunchedEffect(choice, inputRevision, retry) {
        val revision = inputRevision
        supervisorScope {
            listOf("en", "zh").forEach { language ->
                launch {
                    snapshotFlow { queued }.filter { it.revision == revision }.conflate().collect { snapshot ->
                        val segments = liveTranslationSegments(snapshot.text)
                        if (segments.isEmpty()) return@collect
                        val previous = if (language == "en") english.translation else chinese.translation
                        updateResult(language, LiveTargetResult(previous, LiveTargetStatus.UPDATING))
                        val translated = mutableListOf<SelectedTranslation>()
                        try {
                            // Latest speech wins. Backfill older pasted blocks without holding it hostage.
                            segments.asReversed().forEach { segment ->
                                val key = language to segment
                                val result = segmentMemory[key] ?: (translateForTest?.invoke(language, segment)
                                    ?: liveBilingualTranslate(context, google, local, choice, language, segment))
                                currentCoroutineContext().ensureActive()
                                if (revision != inputRevision) return@collect
                                check(result.text.isNotBlank())
                                segmentMemory[key] = result
                                if (segmentMemory.size > 64) segmentMemory.remove(segmentMemory.keys.first())
                                translated.add(result)
                                val complete = translated.size == segments.size
                                updateResult(
                                    language,
                                    LiveTargetResult(
                                        joinedLiveTranslation(translated, complete),
                                        if (complete) LiveTargetStatus.READY else LiveTargetStatus.UPDATING,
                                    ),
                                )
                                if (queued != snapshot && !complete) return@collect
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            currentCoroutineContext().ensureActive()
                            if (revision != inputRevision) return@collect
                            val available = translated.takeIf { it.isNotEmpty() }?.let { joinedLiveTranslation(it, false) }
                            updateResult(language, LiveTargetResult(available ?: previous, LiveTargetStatus.FAILED))
                        }
                    }
                }
            }
        }
    }

    BoxWithConstraints(modifier) {
        // The keyboard may shrink the workspace once. The amount of text, a spinner, and
        // translation replies never participate in calculating pane sizes.
        val headerHeight = if (maxHeight < 280.dp) 32.dp else 42.dp
        val small = maxHeight < 280.dp
        Column(
            Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(if (small) 5.dp else 8.dp),
        ) {
            LiveTranslationResultPane(
                language = "en", title = "英文", latest = english.translation, clear = isBlank,
                headerHeight = headerHeight, modifier = Modifier.weight(1f), onCopy = ::copyResult,
            )
            LiveTranslationResultPane(
                language = "zh", title = "中文", latest = chinese.translation, clear = isBlank,
                headerHeight = headerHeight, modifier = Modifier.weight(1f), onCopy = ::copyResult,
            )
            Card(Modifier.fillMaxWidth().weight(if (small) 0.95f else 0.84f).testTag("live_translate_editor")) {
                Column(Modifier.fillMaxSize().padding(horizontal = 10.dp)) {
                    Row(Modifier.fillMaxWidth().height(headerHeight), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            when {
                                trimmed -> "原文 · 较早内容已截断"
                                draftText.length > LIVE_QUERY_LIMIT -> "原文 · 只翻译最近一段"
                                else -> "原文"
                            },
                            modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelMedium,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        TextButton(
                            onClick = {
                                acceptDraft(TextFieldValue())
                                trimmed = false
                            },
                            enabled = draftText.isNotEmpty(),
                        ) { Text("清空", maxLines = 1) }
                    }
                    val body = MaterialTheme.typography.bodyLarge
                    BasicTextField(
                        value = draft,
                        onValueChange = ::acceptDraft,
                        modifier = Modifier.fillMaxWidth().weight(1f).padding(bottom = 6.dp)
                            .onFocusChanged { editorFocused = it.isFocused }
                            .testTag("live_translate_input"),
                        textStyle = body.copy(color = MaterialTheme.colorScheme.onSurface),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Default,
                        ),
                        decorationBox = { inner ->
                            Box(Modifier.fillMaxSize()) {
                                if (draftText.isEmpty()) {
                                    Text(
                                        "用输入法听写，中英都可以",
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        style = body, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                inner()
                            }
                        },
                    )
                }
            }

            val failed = english.status == LiveTargetStatus.FAILED || chinese.status == LiveTargetStatus.FAILED
            val working = english.status == LiveTargetStatus.UPDATING || chinese.status == LiveTargetStatus.UPDATING
            Row(
                Modifier.fillMaxWidth().height(if (small) 24.dp else 32.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    when {
                        copied -> "已复制"
                        failed -> "翻译未完成，可重试"
                        working -> "正在更新译文"
                        choice == LIVE_ON_DEVICE_CHOICE -> "本机翻译 · 不上传原文"
                        choice == GOOGLE_TRANSLATION_CHOICE -> "Google 在线翻译 · 发送最近原文"
                        else -> "在线翻译 · 发送给所选服务"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f).testTag("live_translate_status").padding(horizontal = 4.dp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (failed) {
                    TextButton(onClick = { retry++ }, modifier = Modifier.testTag("live_translate_retry")) {
                        Text("重试", maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveTranslationResultPane(
    language: String,
    title: String,
    latest: SelectedTranslation?,
    clear: Boolean,
    headerHeight: Dp,
    modifier: Modifier,
    onCopy: (String) -> Unit,
) {
    val scroll = rememberScrollState()
    var shown by remember { mutableStateOf<SelectedTranslation?>(null) }
    var following by remember { mutableStateOf(true) }
    var applyingTail by remember { mutableStateOf(false) }

    LaunchedEffect(scroll) {
        snapshotFlow { Triple(scroll.isScrollInProgress, scroll.canScrollForward, applyingTail) }
            .collect { (moving, canScrollForward, programmatic) ->
                if (!programmatic) {
                    if (moving && canScrollForward) following = false
                    if (!moving && !canScrollForward) following = true
                }
            }
    }
    LaunchedEffect(latest, clear, following, scroll.isScrollInProgress) {
        if (clear) {
            shown = null
            following = true
        } else if (following && !scroll.isScrollInProgress) {
            // Hold the exact previous translation while reading; new translations may rewrap
            // and change preceding lines, so keeping the numerical scroll offset alone is not enough.
            shown = latest
        }
    }
    LaunchedEffect(shown, following, scroll.maxValue) {
        if (following && scroll.maxValue < Int.MAX_VALUE && !scroll.isScrollInProgress) {
            applyingTail = true
            try {
                scroll.scrollTo(scroll.maxValue)
            } finally {
                applyingTail = false
            }
        }
    }

    Card(modifier.fillMaxWidth().testTag("live_translate_$language")) {
        Column(Modifier.fillMaxSize().padding(horizontal = 10.dp)) {
            Row(Modifier.fillMaxWidth().height(headerHeight), verticalAlignment = Alignment.CenterVertically) {
                val label = shown?.label.orEmpty()
                Text(
                    if (label.isEmpty()) title else "$title · $label",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!following && latest != shown) {
                    TextButton(
                        onClick = { following = true },
                        modifier = Modifier.testTag("live_translate_${language}_latest"),
                    ) { Text("回到最新", maxLines = 1) }
                }
                TextButton(onClick = { shown?.text?.let(onCopy) }, enabled = shown != null) {
                    Text("复制", maxLines = 1)
                }
            }
            Column(
                Modifier.fillMaxWidth().weight(1f).testTag("live_translate_${language}_scroll")
                    .verticalScroll(scroll).padding(bottom = 6.dp),
            ) {
                val text = shown?.text
                Text(
                    text ?: "译文会显示在这里",
                    color = if (text == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        }
    }
}
