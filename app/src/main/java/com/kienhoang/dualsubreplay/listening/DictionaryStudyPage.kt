package com.kienhoang.dualsubreplay.listening

import android.content.Context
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
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

/** Local course cards; never export the author-hosted LTWF text. */
internal data class DictionaryStudyCard(
    val id: String, val word: String, val meaning: String, val examples: List<String>,
    val detail: String = "",
)
internal fun dictionaryStudyCards(goal: String, snapshot: DictionarySnapshot, original: LtwfOriginal): List<DictionaryStudyCard> {
    if (isOriginalLtwfGoal(goal)) return original.records(goal).map {
        DictionaryStudyCard("original:" + it.id, it.title, it.displayText, emptyList(),
            it.lesson?.let { n -> "Lesson " + n + " · " + it.id.removePrefix("ltwf-l-") } ?: "Original index")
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
    fun read(id: String): Fsrs6.Memory? = runCatching {
        val j = JSONObject(prefs.getString("memory:" + id, null) ?: return@runCatching null)
        val days = j.getJSONArray("days")
        Fsrs6.Memory(j.getDouble("d"), j.getDouble("s"), j.getLong("last"), j.getLong("due"),
            j.getInt("reviews"), (0 until days.length()).map { days.getString(it) }.toSet())
    }.getOrNull()
    fun rate(id: String, grade: Int): Fsrs6.Memory {
        val result = Fsrs6.review(read(id), grade, System.currentTimeMillis(), LocalDate.now().toString())
        prefs.edit().putString("memory:" + id, JSONObject().put("d", result.difficulty)
            .put("s", result.stabilityDays).put("last", result.lastReview).put("due", result.dueAt)
            .put("reviews", result.reviews).put("days", JSONArray(result.successfulDays.toList())).toString()).apply()
        return result
    }
    fun cursor(goal: String) = prefs.getString("cursor:" + goal, "").orEmpty()
    fun saveCursor(goal: String, id: String) { prefs.edit().putString("cursor:" + goal, id).apply() }
    fun auto() = prefs.getBoolean("auto", true)
    fun saveAuto(value: Boolean) { prefs.edit().putBoolean("auto", value).apply() }
}

@Composable
internal fun DictionaryStudyPage(
    tab: WordTab, snapshot: DictionarySnapshot, original: LtwfOriginal,
    onMode: (String) -> Unit, onLookup: (String) -> Unit, onTest: (String) -> Unit,
    onWebsite: () -> Unit, modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val storage = remember(context) { DictionaryStudyMemory(context) }
    val cards = remember(tab.goalId, snapshot, original) { dictionaryStudyCards(tab.goalId, snapshot, original) }
    val mode = tab.studyMode
    var memoryRevision by remember { mutableIntStateOf(0) }
    val memories = remember(cards, memoryRevision) { cards.mapNotNull { c -> storage.read(c.id)?.let { c.id to it } }.toMap() }
    val due = dictionaryDueCards(cards, memories, System.currentTimeMillis())
    var index by remember(cards, mode) { mutableIntStateOf(dictionaryResumeIndex(cards, storage.cursor(tab.goalId), memories)) }
    var queue by remember(cards, mode) { mutableStateOf(due.map { it.id }) }
    var finished by remember(cards, mode) { mutableStateOf(false) }
    var auto by remember { mutableStateOf(storage.auto()) }
    val card = if (mode == "review") queue.firstOrNull()?.let { id -> cards.firstOrNull { it.id == id } } else cards.getOrNull(index)
    var revealed by remember(card?.id, mode) { mutableStateOf(false) }
    var selected by remember(card?.id, mode) { mutableStateOf("") }
    val voice = rememberWordPronouncer()
    val scroll = rememberScrollState()
    fun say(text: String) { voice.speak(text, "en") }
    fun advance(step: Int = 1) {
        voice.stop()
        if (mode == "review") { queue = queue.drop(1); return }
        val next = index + step
        if (next in cards.indices) {
            index = next
            if (mode == "learn") storage.saveCursor(tab.goalId, cards[next].id)
        } else if (step > 0) {
            finished = true
            if (mode == "learn") storage.saveCursor(tab.goalId, "")
        }
    }
    LaunchedEffect(card?.id, mode, auto, finished) {
        voice.stop()
        scroll.scrollTo(0)
        if (!finished && auto && mode != "speaking") card?.let { say(it.word) }
    }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            listOf("learn" to "Learn", "review" to "Review", "listening" to "Listen", "speaking" to "Speak").forEach { (id, label) ->
                TextButton(onClick = { voice.stop(); onMode(id) }, enabled = mode != id) { Text(label) }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Rated " + memories.size + "/" + cards.size + " · Due " + due.size,
                modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
            Text("Auto audio", style = MaterialTheme.typography.labelSmall)
            Switch(checked = auto, onCheckedChange = { auto = it; storage.saveAuto(it) })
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
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (mode != "listening" || revealed) Text(current.word, style = MaterialTheme.typography.headlineLarge)
                    else Text("Listen and recall the word", style = MaterialTheme.typography.titleLarge)
                    if (mode == "speaking" && !revealed) Text("Say the word aloud first, then compare with the reference.")
                    if (mode != "speaking" || revealed) TextButton(onClick = { say(current.word) }) { Text("Play word") }
                    if (!revealed) Button(onClick = { revealed = true; if (mode == "speaking") say(current.word) }) {
                        Text(if (mode == "speaking") "Play reference & show meaning" else "Show meaning")
                    } else {
                        fun selectWord(word: String) { selected = word; say(word) }
                        DictionaryLinkedText(current.meaning, ::selectWord)
                        TextButton(onClick = { say(current.meaning.take(400)) }) { Text("Read meaning") }
                        current.examples.take(5).forEach { example ->
                            DictionaryLinkedText(example, ::selectWord)
                            TextButton(onClick = { say(example) }) { Text("Play example") }
                        }
                        if (selected.isNotBlank()) Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(selected, Modifier.weight(1f))
                            TextButton(onClick = { voice.stop(); onLookup(selected) }) { Text("Look up ↗") }
                            TextButton(onClick = { selected = "" }) { Text("×") }
                        }
                        if (isOriginalLtwfGoal(tab.goalId)) TextButton(onClick = onWebsite) { Text("Original illustrations & quizzes") }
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
                        storage.rate(current.id, grade)
                        memoryRevision++
                        advance()
                    }, contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp)) { Text(label) }
                }
            }
        } else if (revealed) Text("Self-practice only · no automatic speaking or listening score.", style = MaterialTheme.typography.labelSmall)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(enabled = mode != "review" && index > 0, onClick = { advance(-1) }) { Text("Previous") }
            TextButton(onClick = { advance() }) { Text(if (mode == "review") "Skip" else "Next") }
        }
    }
}
