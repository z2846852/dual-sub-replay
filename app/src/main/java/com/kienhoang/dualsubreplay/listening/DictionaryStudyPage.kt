package com.kienhoang.dualsubreplay.listening

import android.content.Context
import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.kienhoang.dualsubreplay.ui.rememberWordPronouncer
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** Local course cards; never export the author-hosted LTWF text. */
internal data class DictionaryStudyCard(
    val id: String, val word: String, val meaning: String, val examples: List<String>,
    val detail: String = "",
    val previousId: String? = null,
)
internal fun dictionaryStudyCards(goal: String, snapshot: DictionarySnapshot, original: LtwfOriginal): List<DictionaryStudyCard> {
    if (isOriginalLtwfGoal(goal)) return original.records(goal).map {
        DictionaryStudyCard("original:" + it.id, it.title, it.displayText, ltwfStudyExamples(it.text),
            it.lesson?.let { n -> "Lesson " + n + " · " + it.id.removePrefix("ltwf-l-") } ?: "Original index")
    }
    if (goal == CORE_360_GOAL) return core360Lines(snapshot).map { line ->
        val entry = snapshot.lookup(line.word).firstOrNull()
        val sense = entry?.senses?.firstOrNull()
        DictionaryStudyCard("core360:" + line.word, line.word, line.meaning,
            listOfNotNull(line.sentence), entry?.pos.orEmpty(),
            previousId = if (entry != null && sense != null) "sense:" + entry.id + "/" + sense.id else null)
    }
    return snapshot.goals.firstOrNull { it.id == goal }?.members.orEmpty().mapNotNull { word ->
        val entry = snapshot.lookup(word).firstOrNull() ?: return@mapNotNull null
        val sense = entry.senses.firstOrNull() ?: return@mapNotNull null
        DictionaryStudyCard("sense:" + entry.id + "/" + sense.id, word, sense.definition, sense.examples, entry.pos)
    }
}
internal fun dictionaryDueCards(cards: List<DictionaryStudyCard>, memories: Map<String, Fsrs6.Memory>, now: Long) =
    cards.filter { memories[it.id]?.dueAt?.let { due -> due <= now } == true }
        .sortedBy { memories.getValue(it.id).dueAt }
internal fun dictionaryResumeIndex(cards: List<DictionaryStudyCard>, cursor: String, memories: Map<String, Fsrs6.Memory>): Int {
    val index = cards.indexOfFirst { it.id == cursor }
    return if (index >= 0) index else cards.indexOfFirst { it.id !in memories }.coerceAtLeast(0)
}

/** Meaning self-recall has its own local state; audio and speaking practice do not inflate it. */
private class DictionaryStudyMemory(context: Context) {
    private val prefs = context.getSharedPreferences("dictionary_study_v1", Context.MODE_PRIVATE)
    fun legacy(id: String): Fsrs6.Memory? = runCatching {
        if (prefs.getBoolean("migrated:" + id, false)) return@runCatching null
        dictionaryStudyMemoryFromJson(JSONObject(prefs.getString("memory:" + id, null) ?: return@runCatching null))
    }.getOrNull()
    fun markMigrated(ids: Set<String>) {
        val edit = prefs.edit()
        ids.forEach { edit.putBoolean("migrated:" + it, true) }
        edit.apply()
    }
    fun cursor(goal: String) = prefs.getString("cursor:" + goal, "").orEmpty()
    fun saveCursor(goal: String, id: String) { prefs.edit().putString("cursor:" + goal, id).apply() }
    fun auto() = prefs.getBoolean("auto", true)
    fun saveAuto(value: Boolean) { prefs.edit().putBoolean("auto", value).apply() }
    fun reviewDraft(id: String): String? = prefs.getString("core360-review:" + id, null)
    fun saveReviewDraft(id: String, raw: String?) { prefs.edit().putString("core360-review:" + id, raw).apply() }
}

@Composable
internal fun DictionaryStudyPage(
    tab: WordTab, snapshot: DictionarySnapshot, original: LtwfOriginal, store: ListeningStore,
    onMode: (String) -> Unit, onLookup: (String) -> Unit, onTest: (String) -> Unit,
    onWebsite: () -> Unit, modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val storage = remember(context) { DictionaryStudyMemory(context) }
    val cards = remember(tab.goalId, snapshot, original) { dictionaryStudyCards(tab.goalId, snapshot, original) }
    val mode = tab.studyMode
    val storeState by store.state.collectAsStateWithLifecycle()
    LaunchedEffect(cards) {
        if (tab.goalId == CORE_360_GOAL) return@LaunchedEffect
        val legacy = cards.mapNotNull { c -> storage.legacy(c.id)?.let { c.id to (c.word to it) } }.toMap()
        store.migrateDictionaryStudyMemory(legacy)
        storage.markMigrated(legacy.keys)
    }
    val memories = remember(cards, storeState.recallRevision) {
        val shared = PracticalStats.progress(store.reviewableEvents()).filter { it.mode == "meaning" }.associateBy { it.id }
        cards.mapNotNull { c -> (shared[dictionaryStudyItemId(c.id)]?.memory ?: storage.legacy(c.id))?.let { c.id to it } }.toMap()
    }
    val speechMemories = remember(cards, storeState.recallRevision) {
        val shared = PracticalStats.progress(store.reviewableEvents()).filter { it.mode == "pronounce" }.associateBy { it.id }
        cards.mapNotNull { c -> shared[dictionaryStudyItemId(c.id)]?.memory?.let { c.id to it } }.toMap()
    }
    val due = dictionaryDueCards(cards, memories, System.currentTimeMillis())
    var index by remember(cards, mode) { mutableIntStateOf(dictionaryResumeIndex(cards, storage.cursor(tab.goalId), memories)) }
    var queue by remember(cards, mode) { mutableStateOf(due.map { it.id }) }
    var reviewLoading by remember(cards, mode) { mutableStateOf(mode == "review" && tab.goalId == CORE_360_GOAL) }
    LaunchedEffect(cards, mode) {
        if (mode == "review" && tab.goalId == CORE_360_GOAL) {
            queue = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                fun currentMemories() = PracticalStats.progress(store.reviewableEvents())
                    .filter { it.mode == "meaning" }.associateBy { it.id }
                val existing = currentMemories()
                val known = cards.filter { dictionaryStudyItemId(it.id) in existing }.map { it.id }.toSet()
                val prior = cards.mapNotNull { card ->
                    if (card.id in known) return@mapNotNull null
                    val older = card.previousId ?: return@mapNotNull null
                    val memory = existing[dictionaryStudyItemId(older)]?.memory ?: storage.legacy(older)
                        ?: return@mapNotNull null
                    card.id to (card.word to memory)
                }.toMap()
                val seeds = core360ReviewSeeds(context, cards, known + prior.keys, System.currentTimeMillis())
                store.migrateDictionaryStudyMemory(prior + seeds)
                val refreshed = currentMemories()
                val scheduled = cards.mapNotNull { c ->
                    refreshed[dictionaryStudyItemId(c.id)]?.memory?.let { c.id to it }
                }.toMap()
                dictionaryDueCards(cards, scheduled, System.currentTimeMillis()).map { it.id }
            }
            reviewLoading = false
        }
    }
    var finished by remember(cards, mode) { mutableStateOf(false) }
    var showOriginal by remember { mutableStateOf(false) }
    var originalGroup by remember { mutableStateOf<String?>(null) }
    var autoFollow by remember(mode) { mutableStateOf(false) }
    var pendingSpeech by remember { mutableStateOf<String?>(null) }
    var speechMessage by remember { mutableStateOf("") }
    var auto by remember { mutableStateOf(storage.auto()) }
    val card = if (mode == "review") queue.firstOrNull()?.let { id -> cards.firstOrNull { it.id == id } } else cards.getOrNull(index)
    var revealed by remember(card?.id, mode) { mutableStateOf(false) }
    var selected by remember(card?.id, mode) { mutableStateOf("") }
    val voice = rememberWordPronouncer()
    val audioScope = rememberCoroutineScope()
    var reading by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var offlinePanel by remember { mutableStateOf(false) }
    val scroll = rememberScrollState()
    fun say(text: String) {
        reading?.cancel()
        voice.speak(text, "en")
    }
    fun sayFull(text: String) {
        reading?.cancel()
        voice.stop()
        reading = audioScope.launch {
            for (part in dictionaryAudioChunks(text)) {
                val completed = kotlinx.coroutines.CompletableDeferred<Boolean>()
                voice.speak(part, "en") { completed.complete(it) }
                if (!completed.await()) break
            }
        }
    }
    fun advance(step: Int = 1) {
        reading?.cancel()
        voice.stop()
        pendingSpeech = null
        speechMessage = ""
        if (mode == "review") { queue = queue.drop(1); return }
        val next = index + step
        if (mode == "learn" && step > 0 && tab.goalId == LTWF_COURSE) {
            val group = card?.let { ltwfGroupForRecord(it.id) }
            val nextGroup = cards.getOrNull(next)?.let { ltwfGroupForRecord(it.id) }
            if (group != null && group != nextGroup) {
                originalGroup = group
                showOriginal = true
            }
        }
        if (next in cards.indices) {
            index = next
            if (mode == "learn") storage.saveCursor(tab.goalId, cards[next].id)
        } else if (step > 0) {
            finished = true
            if (mode == "learn") storage.saveCursor(tab.goalId, "")
        }
    }
    val recognizer = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val target = card
        val attempted = pendingSpeech
        pendingSpeech = null
        if (target != null && attempted == target.id && mode == "speaking") {
            val heard = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull().orEmpty()
            if (result.resultCode != Activity.RESULT_OK || heard.isBlank()) {
                autoFollow = false
                speechMessage = "No recognition result. Retry when ready."
            } else {
                val passed = ListeningRecallCheck.compare(target.word, heard).perfect
                store.recordDictionaryStudy(target.id, target.word, if (passed) 3 else 1, "pronounce")
                if (passed && autoFollow) advance()
                else {
                    autoFollow = false
                    speechMessage = if (passed) "Matched: " + heard else "Expected: " + target.word + " · Heard: " + heard
                }
            }
        }
    }
    fun startFollow(target: DictionaryStudyCard) {
        if (pendingSpeech != null) return
        speechMessage = "Playing reference…"
        pendingSpeech = target.id
        voice.speak(target.word, "en") { played ->
            if (pendingSpeech == target.id) {
                if (!played) {
                    pendingSpeech = null
                    autoFollow = false
                    speechMessage = "Reference audio unavailable. Retry."
                } else {
                    speechMessage = "Speak now"
                    try {
                        recognizer.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
                            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Repeat: " + target.word))
                    } catch (_: Exception) {
                        pendingSpeech = null
                        autoFollow = false
                        speechMessage = "Speech recognition service unavailable."
                    }
                }
            }
        }
    }
    LaunchedEffect(card?.id, mode, auto, finished, showOriginal, autoFollow, offlinePanel) {
        reading?.cancel()
        voice.stop()
        pendingSpeech = null
        scroll.scrollTo(0)
        if (!finished && !showOriginal && !offlinePanel) {
            if (mode == "speaking" && autoFollow) card?.let { startFollow(it) }
            else if (auto && mode != "speaking" && (mode != "listening" || isOriginalLtwfGoal(tab.goalId))) card?.let { say(it.word) }
        }
    }
    if (showOriginal) OriginalLessonDialog(originalGroup) { showOriginal = false }
    if (offlinePanel) DictionaryOfflineDialog(tab.goalId, cards, snapshot, original) { offlinePanel = false }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            listOf("learn" to "Learn", "review" to "Review", "listening" to "Listen", "speaking" to "Speak").forEach { (id, label) ->
                TextButton(onClick = { voice.stop(); onMode(id) }, enabled = mode != id) { Text(label) }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (mode == "speaking") "Speech attempts " + speechMemories.size + "/" + cards.size
                else "Rated " + memories.size + "/" + cards.size + " · Due " + due.size,
                modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
            Text("Auto audio", style = MaterialTheme.typography.labelSmall)
            Switch(checked = auto, onCheckedChange = { auto = it; storage.saveAuto(it) })
        }
        TextButton(onClick = {
            reading?.cancel(); voice.stop(); autoFollow = false; pendingSpeech = null; offlinePanel = true
        }, enabled = cards.isNotEmpty()) { Text("Offline resources · Download / verify") }
        if (reviewLoading) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("正在读取到期词卡…")
            return@Column
        }
        if (cards.isEmpty()) {
            Text("No local course cards. Download the original or sync English first.")
            return@Column
        }
        if (card == null || finished) {
            Text(if (mode == "review") "No more due cards in this session." else "End of this course pass.", style = MaterialTheme.typography.titleLarge)
            Button(onClick = {
                if (mode == "review") queue = dictionaryDueCards(cards, memories, System.currentTimeMillis()).map { it.id }
                else { index = dictionaryResumeIndex(cards, "", memories); finished = false; if (mode == "learn") storage.saveCursor(tab.goalId, cards[index].id) }
            }) { Text(if (mode == "review") "Check due cards" else "Start another pass") }
            if (mode != "learn") TextButton(onClick = { onMode("learn") }) { Text("Back to Learn") }
            return@Column
        }
        val current = card
        val position = cards.indexOfFirst { it.id == current.id } + 1
        Text(if (mode == "review") "${queue.size} remaining" else "$position / ${cards.size}" +
            if (current.detail.isNotBlank()) " · " + current.detail else "", style = MaterialTheme.typography.labelMedium)
        LinearProgressIndicator(progress = { position.toFloat() / cards.size }, modifier = Modifier.fillMaxWidth())
        val coreReview = mode == "review" && tab.goalId == CORE_360_GOAL
        if (coreReview) {
            val raw = remember(current.id, mode) { storage.reviewDraft(current.id) }
            val question = remember(current, snapshot, raw) {
                WordDrillAttempt.restoreQuestion(raw, current.word)
                    ?: dictionaryDrillQuestion(snapshot, current.word, current.meaning, current.examples.firstOrNull())
            }
            if (question != null) {
                key(current.id) {
                    var answer by remember(question) { mutableStateOf(WordDrillAttempt.decode(raw, question)) }
                    WordListeningMeaningDrill(question, Modifier.weight(1f),
                        definitionFor = { drillDefinition(snapshot, it) },
                        savedAttempt = answer,
                        onAttemptChanged = {
                            answer = it
                            storage.saveReviewDraft(current.id, it.encode(question))
                        },
                        onLookupWord = onLookup,
                        onNext = {
                            val grade = when {
                                answer.state.revealed -> 1
                                answer.state.selected == null -> 1
                                answer.state.wrong.isNotEmpty() -> 2
                                else -> 3
                            }
                            store.recordDictionaryStudy(current.id, current.word, grade, "meaning", "review", selfAssessed = false)
                            storage.saveReviewDraft(current.id, null)
                            advance()
                        })
                }
                return@Column
            }
        }
        if (mode == "listening" && !isOriginalLtwfGoal(tab.goalId)) {
            val question = remember(current, snapshot) {
                dictionaryDrillQuestion(snapshot, current.word, current.meaning, current.examples.firstOrNull())
            }
            if (question != null) {
                key(current.id) {
                    WordListeningMeaningDrill(question, Modifier.weight(1f),
                        onBack = if (index > 0) ({ advance(-1) }) else null,
                        definitionFor = { drillDefinition(snapshot, it) },
                    ) { advance() }
                }
                return@Column
            }
        }
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (mode != "listening" || revealed) Text(current.word, style = MaterialTheme.typography.headlineLarge)
                    else Text("Listen and recall the word", style = MaterialTheme.typography.titleLarge)
                    if (mode == "speaking") {
                        Text("Reference plays, then the phone's speech recognizer checks the spoken word. This is a recognition check, not an acoustic pronunciation score.")
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Auto follow & advance", modifier = Modifier.weight(1f))
                            Switch(checked = autoFollow, onCheckedChange = {
                                if (!it) { voice.stop(); pendingSpeech = null; speechMessage = "" }
                                autoFollow = it
                            })
                        }
                        Button(enabled = pendingSpeech == null, onClick = { startFollow(current) }) { Text("Play & repeat") }
                        if (speechMessage.isNotBlank()) Text(speechMessage)
                    }
                    if (mode != "speaking" || revealed) TextButton(enabled = pendingSpeech == null, onClick = { say(current.word) }) { Text("Play word") }
                    if (!revealed) Button(enabled = pendingSpeech == null, onClick = { revealed = true; if (mode == "speaking") say(current.word) }) {
                        Text(if (mode == "speaking") "Play reference & show meaning" else "Show meaning")
                    } else {
                        fun selectWord(word: String) { if (pendingSpeech == null) { selected = word; say(word) } }
                        if (tab.goalId == LTWF_COURSE && current.detail.startsWith("Lesson ")) {
                            OriginalWordIllustrations(current.id)
                        }
                        DictionaryLinkedText(current.meaning, ::selectWord)
                        TextButton(enabled = pendingSpeech == null, onClick = { sayFull(current.meaning) }) { Text("Read meaning") }
                        current.examples.forEach { example ->
                            DictionaryLinkedText(example, ::selectWord)
                            TextButton(enabled = pendingSpeech == null, onClick = { sayFull(example) }) { Text("Play example") }
                        }
                        if (selected.isNotBlank()) Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(selected, Modifier.weight(1f))
                            TextButton(enabled = pendingSpeech == null, onClick = { voice.stop(); onLookup(selected) }) { Text("Look up ↗") }
                            TextButton(onClick = { selected = "" }) { Text("×") }
                        }
                        if (isOriginalLtwfGoal(tab.goalId)) TextButton(onClick = {
                            autoFollow = false
                            pendingSpeech = null
                            voice.stop()
                            originalGroup = ltwfGroupForRecord(current.id)
                            showOriginal = true
                        }) { Text("Original illustrations & quiz") }
                        else if (mode == "learn") TextButton(onClick = { voice.stop(); onTest(current.word) }) { Text("Meaning quiz") }
                    }
                }
            }
            voice.message?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
            if (voice.showSpeechSettings) TextButton(onClick = { voice.openSpeechSettings() }) { Text("Speech settings") }
        }
        if (revealed && mode in listOf("learn", "review")) {
            Text("Rate your recall before revealing the answer.", style = MaterialTheme.typography.labelSmall)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(1 to "Again", 2 to "Hard", 3 to "Good").forEach { (grade, label) ->
                    OutlinedButton(modifier = Modifier.weight(1f), onClick = {
                        store.recordDictionaryStudy(current.id, current.word, grade, "meaning", mode)
                        advance()
                    }, contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp)) { Text(label) }
                }
            }
        } else if (revealed && mode == "listening") Text("Self-practice only · no automatic listening score.", style = MaterialTheme.typography.labelSmall)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(enabled = pendingSpeech == null && mode != "review" && index > 0, onClick = { autoFollow = false; advance(-1) }) { Text("Previous") }
            TextButton(enabled = pendingSpeech == null, onClick = { autoFollow = false; advance() }) { Text(if (mode == "review") "Skip" else "Next") }
        }
    }
}
