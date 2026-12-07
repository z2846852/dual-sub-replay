package com.kienhoang.dualsubreplay.listening

import android.content.Context
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import com.kienhoang.dualsubreplay.assistant.*
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.collect
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

private fun practiceJson(q: DictionaryPractice): JSONObject = JSONObject()
    .put("id",q.id).put("version",q.version).put("word",q.word).put("entry",q.entryId).put("sense",q.senseId)
    .put("options",JSONArray(q.options)).put("correct",q.correct).put("confidence",q.confidence)
    .put("selected",q.selected).put("assisted",q.assisted).put("result",q.result)
private fun decodePractice(obj: JSONObject?): DictionaryPractice? = obj?.let {
    runCatching {
        val array = it.getJSONArray("options")
        val options = (0 until array.length()).map { i -> array.getString(i) }
        val correct = it.getInt("correct")
        require(options.size == 4 && correct in options.indices && options.distinct().size == 4)
        DictionaryPractice(it.getString("id"),it.getString("version"),it.getString("word"),
            it.getString("entry"),it.getString("sense"),options,correct,it.optString("confidence"),
            it.optInt("selected",-1),it.optBoolean("assisted"),it.optString("result"))
    }.getOrNull()
}
private fun decodeTabs(raw: String): WordTabs = runCatching {
    val obj = JSONObject(raw)
    val list = obj.getJSONArray("tabs")
    val tabs = (0 until list.length()).map { index ->
        val t = list.getJSONObject(index)
        WordTab(t.getString("id"), t.getString("input"), t.optString("query"), t.optString("goal"), t.optInt("scroll").coerceAtLeast(0),decodePractice(t.optJSONObject("practice")),t.optString("study_mode"))
    }.filterNot { it.studyMode == "sentence-lesson" }.distinctBy { it.id }
    WordTabs(tabs, obj.optString("active").takeIf { id -> tabs.any { it.id == id } } ?: tabs.lastOrNull()?.id.orEmpty())
}.getOrDefault(WordTabs())
private fun encodeTabs(state: WordTabs): String = JSONObject().put("active", state.activeId)
    .put("tabs", JSONArray().apply { state.tabs.forEach { t ->
        put(JSONObject().put("id",t.id).put("input",t.input).put("query",t.query).put("goal",t.goalId).put("scroll",t.scroll).put("practice",t.practice?.let(::practiceJson)).put("study_mode",t.studyMode))
    } }).toString()
private fun newWordTab(input: String = "", goal: String = "") =
    WordTab(UUID.randomUUID().toString(), input, dictionaryWord(input), goal)

@Composable
internal fun DictionaryWorkspaceDialog(
    store: ListeningStore,
    revision: Int,
    onClose: () -> Unit,
) = DictionaryWorkspaceDialog(store, revision, initialWord = null, onClose = onClose)

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DictionaryWorkspaceDialog(
    store: ListeningStore,
    revision: Int,
    initialWord: String?,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("dictionary_workspace", Context.MODE_PRIVATE) }
    var data by remember { mutableStateOf<DictionarySnapshot?>(null) }
    var original by remember { mutableStateOf(LtwfOriginal.Empty) }
    var originalBusy by remember { mutableStateOf(false) }
    var originalError by remember { mutableStateOf("") }
    val originalScope = rememberCoroutineScope()
    fun installOriginal() {
        if (originalBusy) return
        originalBusy = true
        originalError = ""
        originalScope.launch {
            try {
                original = withContext(Dispatchers.IO) { LtwfOriginalCache(context).install() }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { originalError = "Original download failed. Existing source is unchanged." }
            finally { originalBusy = false }
        }
    }
    fun openOriginalSite() {
        runCatching {
            context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,android.net.Uri.parse(LTWF_SITE))
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { originalError = "Cannot open the original website." }
    }
    var loadError by remember { mutableStateOf(false) }
    var pages by remember { mutableStateOf(decodeTabs(prefs.getString("tabs", "").orEmpty())) }
    var order by remember { mutableStateOf(prefs.getString("goal_order", "").orEmpty().split("|").filter { it.isNotBlank() }) }
    var hidden by remember { mutableStateOf(prefs.getStringSet("hidden_goals", emptySet()).orEmpty().toSet()) }
    var showHidden by remember { mutableStateOf(false) }
    var offlineGoal by remember { mutableStateOf<String?>(null) }
    var showGoals by remember { mutableStateOf(prefs.getBoolean("show_goals", pages.active == null) || pages.active == null) }
    // Tabs and active id are already durable; remember whether the Goals or active tab was showing.
    androidx.compose.runtime.SideEffect { prefs.edit().putBoolean("show_goals", showGoals).apply() }
    var menu by remember { mutableStateOf("") }
    val scroll = rememberScrollState()
    fun savePages(next: WordTabs) {
        pages = next
        prefs.edit().putString("tabs", encodeTabs(next)).apply()
    }
    LaunchedEffect(initialWord) {
        initialWord?.takeIf { it.isNotBlank() }?.let {
            savePages(pages.openExternalWord(newWordTab(it)))
            showGoals = false
        }
    }
    fun open(input: String = "", goal: String = "", test: Boolean = false) {
        val tab = newWordTab(input, goal)
        val question = if (test && !isOriginalLtwfGoal(goal)) data?.let { dictionaryPractice(it, input) } else null
        savePages(pages.open(tab.copy(practice = question)))
        showGoals = false
    }
    fun openStudy(goal: String, mode: String = "learn") {
        val existing = pages.tabs.firstOrNull { it.goalId == goal && it.studyMode.isNotBlank() && it.studyMode != "sentence-lesson" }
        savePages(if (existing != null) pages.update(existing.copy(studyMode = mode)).select(existing.id) else pages.open(newWordTab(goal = goal).copy(studyMode = mode)))
        showGoals = false
    }
    var coreLessonOpen by remember { mutableStateOf(false) }
    fun openCoreLesson() {
        ReplayFeatureUsage.record(context, ReplayFeature.CORE_WORDS)
        coreLessonOpen = true
    }
    fun closeTabs(ids: Set<String>, preferred: String = "") {
        savePages(pages.close(ids, preferred))
        if (pages.active == null) showGoals = true
        menu = ""
    }
    fun saveOrder(next: List<String>) { order = next; prefs.edit().putString("goal_order", next.joinToString("|")).apply() }
    fun toggleHidden(id: String) {
        hidden = if (id in hidden) hidden - id else hidden + id
        prefs.edit().putStringSet("hidden_goals", hidden).apply()
    }
    LaunchedEffect(Unit) {
        val result = withContext(Dispatchers.IO) { runCatching { LtwfOriginalCache(context).read() } }
        result.onSuccess { original = it }.onFailure { originalError = "Could not read the original local dictionary." }
    }
    LaunchedEffect(revision) {
        val result = withContext(Dispatchers.IO) {
            val cache = OfflineDictionaryCache(context)
            try { runCatching { cache.readSnapshot() } } finally { cache.close() }
        }
        result.onSuccess { data = it; loadError = false; saveOrder(orderedDictionaryGoals(order, (it.goals + original.goals()).map { g -> g.id })) }
            .onFailure { loadError = true }
    }
    LaunchedEffect(pages.tabs.size) { if (pages.tabs.isNotEmpty()) scroll.animateScrollTo(scroll.maxValue) }
    offlineGoal?.let { id ->
        val snapshot = data ?: DictionarySnapshot.Empty
        val cards = remember(id, snapshot, original) { dictionaryStudyCards(id, snapshot, original) }
        DictionaryOfflineDialog(id, cards, snapshot, original) { offlineGoal = null }
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Vocabulary", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    TextButton(onClick = { showGoals = true }) { Text("Goals") }
                    TextButton(onClick = onClose) { Text("Close") }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).horizontalScroll(scroll), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        pages.tabs.forEach { tab ->
                            Box {
                                Card {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text((if (tab.studyMode.isNotBlank()) "Study · " else "") + tab.query.ifBlank { (data?.goals.orEmpty() + original.goals()).firstOrNull { it.id == tab.goalId }?.title ?: tab.input.ifBlank { "New" } },
                                            color = if (!showGoals && tab.id == pages.activeId) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.combinedClickable(onClick = { savePages(pages.select(tab.id)); showGoals = false },
                                                onLongClick = { menu = tab.id }).padding(10.dp))
                                        Text("×", modifier = Modifier.clickable { closeTabs(setOf(tab.id)) }.padding(9.dp))
                                    }
                                }
                                DropdownMenu(expanded = menu == tab.id, onDismissRequest = { menu = "" }) {
                                    listOf("current" to "Close tab", "left" to "Close tabs to the left",
                                        "right" to "Close tabs to the right", "others" to "Close other tabs").forEach { (action, label) ->
                                        val targets = pages.targets(tab.id, action)
                                        DropdownMenuItem(text = { Text("$label (${targets.size})") }, enabled = targets.isNotEmpty(),
                                            onClick = { closeTabs(targets, tab.id) })
                                    }
                                }
                            }
                        }
                    }
                    TextButton(onClick = { open() }, modifier = Modifier.testTag("dictionary_new_tab")) { Text("+") }
                }
                HorizontalDivider()
                val snapshot = data
                val tab = pages.active
                if (showGoals || tab == null || !isOriginalLtwfGoal(tab.goalId)) {
                    if (loadError) Text("Could not read the local dictionary. Existing data has not been deleted.")
                    else if (snapshot == null) Text("Reading local dictionary…", style = MaterialTheme.typography.labelSmall)
                    else if (snapshot.version.isBlank()) Text("English snapshot pending daily sync.", style = MaterialTheme.typography.labelSmall)
                }
                if (showGoals || tab == null) {
                    val goals = (snapshot?.goals.orEmpty() + original.goals()).associateBy { it.id }
                    val ordered = orderedDictionaryGoals(order, goals.keys.toList())
                    Text(if (snapshot?.version.isNullOrBlank()) "Offline dictionary not installed" else
                        "${snapshot?.byWord?.size ?: 0} headwords · ${snapshot?.version}", style = MaterialTheme.typography.labelSmall)
                    Text("Coverage is dictionary availability, not learned vocabulary or test score.", style = MaterialTheme.typography.labelSmall)
                    TextButton(onClick = { showHidden = !showHidden }) { Text(if (showHidden) "Hide inactive goals" else "Show hidden goals (${hidden.size})") }
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        item {
                            Button(onClick = ::openCoreLesson, modifier = Modifier.fillMaxWidth().testTag("core360_course_open")) {
                                Text("360 高频词 · 开始 / 继续训练")
                            }
                            OutlinedButton(onClick = { openStudy(CORE_360_GOAL, "review") },
                                modifier = Modifier.fillMaxWidth().testTag("core360_review_open")) { Text("360 词 · 记忆曲线复习") }
                        }
                        if (originalError.isNotBlank()) item { Text(originalError,color=MaterialTheme.colorScheme.error) }
                        items(ordered.filter { showHidden || it !in hidden }, key = { it }) { id ->
                            val goal = goals.getValue(id)
                            Card(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(10.dp)) {
                                    Text(goal.title, style = MaterialTheme.typography.titleMedium)
                                    Text(if (isOriginalLtwfGoal(id)) {
                                        if (goal.pending) "Original source not downloaded"
                                        else original.records(id).size.toString() + " original records · David Bullock"
                                    } else  "${goal.available} definitions / ${goal.members.size} listed" +
                                        (goal.target?.let { " / $it target" } ?: "") + if (goal.pending) " · pending source" else "",
                                        style = MaterialTheme.typography.bodySmall)
                                    if (!goal.pending && goal.available > 0) {
                                        Button(onClick = { if (id == CORE_360_GOAL) openCoreLesson() else openStudy(id) }, modifier = Modifier.fillMaxWidth()) {
                                            Text(if (id == CORE_360_GOAL) "360 听说释义训练" else "Learn / Review")
                                        }
                                    } else if (!isOriginalLtwfGoal(id) && goal.available > 0) {
                                        Button(onClick = { openStudy(id) }, modifier = Modifier.fillMaxWidth()) { Text("Learn available words") }
                                    }
                                    if (goal.available > 0) TextButton(onClick = { offlineGoal = id }) { Text("Download offline resources") }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (isOriginalLtwfGoal(id)) {
                                            if (goal.pending) TextButton(enabled = !originalBusy,onClick = { installOriginal() }) {
                                                Text(if (originalBusy) "Downloading…" else "Download original")
                                            } else TextButton(onClick = { open(goal = id) }) { Text("Explore") }
                                            TextButton(onClick = { openOriginalSite() }) { Text("Website") }
                                        } else {
                                            TextButton(enabled = goal.available > 0, onClick = { open(goal = id) }) { Text("Explore") }
                                            TextButton(enabled = goal.available > 0, onClick = {
                                                goal.members.firstOrNull { it in (snapshot?.byWord ?: emptyMap()) }?.let { open(it, id, test = true) }
                                            }) { Text("Test") }
                                        }
                                        TextButton(onClick = { saveOrder(moveDictionaryGoal(ordered, id, -1)) }, enabled = ordered.firstOrNull() != id) { Text("↑") }
                                        TextButton(onClick = { saveOrder(moveDictionaryGoal(ordered, id, 1)) }, enabled = ordered.lastOrNull() != id) { Text("↓") }
                                        TextButton(onClick = { toggleHidden(id) }) { Text(if (id in hidden) "Restore" else "Hide") }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    val current = snapshot ?: DictionarySnapshot.Empty
                    androidx.compose.runtime.key(tab.id) {
                        if (tab.studyMode.isNotBlank()) {
                            DictionaryStudyPage(tab, current, original, store,
                                onMode = { savePages(pages.update(tab.copy(studyMode = it))) },
                                onLookup = { open(it, if (isOriginalLtwfGoal(tab.goalId)) tab.goalId else "") },
                                onTest = { word -> open(word, tab.goalId, test = true) },
                                onWebsite = { openOriginalSite() },
                                modifier = Modifier.weight(1f))
                        } else if (isOriginalLtwfGoal(tab.goalId)) {
                            TextButton(onClick = { openStudy(tab.goalId) }) { Text("Start / Resume lesson") }
                            LtwfWordPage(tab,original,onUpdate={ updated -> savePages(pages.update(updated)) },
                                onOpen={ open(it,tab.goalId) },onWebsite={ openOriginalSite() })
                        } else {
                            if (tab.goalId.isNotBlank()) TextButton(onClick = { openStudy(tab.goalId) }) { Text("Start / Resume learning") }
                            DictionaryWordPage(tab, current, onUpdate = { updated -> savePages(pages.update(updated)) },
                                onOpen = { open(it) }, onReview = { store.recordDictionaryPractice(it) })
                        }
                    }
                }
            }
        }
    }
    if (coreLessonOpen) Core360LessonDialog(store, data) {
        coreLessonOpen = false
        // The nested lookup workspace may have opened or closed tabs while the course was visible.
        pages = decodeTabs(prefs.getString("tabs", "").orEmpty())
        showGoals = prefs.getBoolean("show_goals", pages.active == null) || pages.active == null
    }
}

@Composable
private fun DictionaryWordPage(tab: WordTab, snapshot: DictionarySnapshot, onUpdate: (WordTab) -> Unit, onOpen: (String) -> Unit, onReview: (DictionaryPractice) -> Unit) {
    val entries = snapshot.lookup(tab.query)
    val practice = tab.practice
    val showDefinition = practice == null || practice.complete
    var showStandard by remember(tab.id,tab.query) { mutableStateOf(false) }
    val easy = entries.filter { it.pos == "simple" }
    val standard = entries.filter { it.pos != "simple" }
    fun finish(q: DictionaryPractice, selection: Int, certain: Boolean, blocked: Boolean = false) {
        val completed = q.finish(selection,certain,blocked)
        onReview(completed)
        onUpdate(tab.copy(practice = completed))
    }
    fun openWord(word: String) {
        onUpdate(tab.copy(input = word, query = dictionaryWord(word), scroll = 0,
            practice = if (tab.practice != null) dictionaryPractice(snapshot,word) else null))
    }
    val goal = snapshot.goals.firstOrNull { it.id == tab.goalId }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = tab.scroll)
    // Keep the index even when the user jumps between independent tabs.
    val latestTab by androidx.compose.runtime.rememberUpdatedState(tab)
    val latestUpdate by androidx.compose.runtime.rememberUpdatedState(onUpdate)
    LaunchedEffect(tab.id, tab.query) {
        snapshotFlow { listState.firstVisibleItemIndex }.collect { index ->
            if (index != latestTab.scroll) latestUpdate(latestTab.copy(scroll = index))
        }
    }
    val prefix = dictionaryWord(tab.input)
    val candidates = remember(snapshot.version, prefix, goal?.id) {
        val words = goal?.members?.asSequence() ?: snapshot.byWord.keys.asSequence()
        words.filter { it in snapshot.byWord && (prefix.isBlank() || it.startsWith(prefix)) }.take(50).toList()
    }
    LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        item {
            if (goal != null) Text(goal.title, style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(value = tab.input, onValueChange = { onUpdate(tab.copy(input = it.take(100))) },
                label = { Text("English word or phrase") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("dictionary_word_input"))
            Button(enabled = prefix.isNotBlank(), onClick = { openWord(prefix) }, modifier = Modifier.fillMaxWidth()) { Text("Open word") }
            if (tab.query.isNotBlank() && entries.isEmpty()) Text("No local definition for ${tab.query}. No answer has been invented.")
        }
        if (practice != null) item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(practice.word, style = MaterialTheme.typography.headlineMedium)
                    Text("Meaning practice · unreviewed options", style = MaterialTheme.typography.labelSmall)
                    if (practice.confidence.isBlank() && !practice.complete) {
                        Text("Do you know this word?")
                        Row {
                            TextButton(onClick = { onUpdate(tab.copy(practice = practice.copy(confidence = "know"))) }) { Text("I know") }
                            TextButton(onClick = { onUpdate(tab.copy(practice = practice.copy(confidence = "unsure"))) }) { Text("Not sure") }
                            TextButton(onClick = { finish(practice,-1,false) }) { Text("I don't know") }
                        }
                    } else {
                        practice.options.forEachIndexed { index, option ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TextButton(enabled = !practice.complete, onClick = {
                                    onUpdate(tab.copy(practice = practice.copy(selected = index)))
                                }) {
                                    Text(('A' + index).toString() +
                                        (if (practice.complete && index == practice.correct) " ✓" else if (practice.selected == index) " •" else ""))
                                }
                                Column(Modifier.weight(1f)) {
                                    DictionaryLinkedText(option) { word ->
                                        if (!practice.complete) onUpdate(tab.copy(practice = practice.copy(assisted = true)))
                                        onOpen(word)
                                    }
                                }
                            }
                        }
                        if (!practice.complete) {
                            Row {
                                TextButton(enabled = practice.selected >= 0, onClick = { finish(practice,practice.selected,true) }) { Text("I knew it") }
                                TextButton(onClick = { finish(practice,practice.selected,false) }) { Text("Not sure") }
                            }
                            TextButton(onClick = { finish(practice,-1,false,true) }) { Text("Can't read the options") }
                        } else {
                            Text("Result: " + practice.result)
                            TextButton(onClick = {
                                val words = goal?.members.orEmpty().filter { it in snapshot.byWord }
                                val next = words.getOrNull(words.indexOf(tab.query) + 1)
                                if (goal == null) openWord(tab.query) else if (next != null) openWord(next)
                            }, enabled = goal == null || goal.members.filter { it in snapshot.byWord }.lastOrNull() != tab.query) {
                                Text(if (goal == null) "Practice again" else if (goal.members.filter { it in snapshot.byWord }.lastOrNull() == tab.query) "End of goal" else "Next word")
                            }
                        }
                    }
                    if (!practice.complete) TextButton(onClick = {
                        onUpdate(tab.copy(practice = practice.copy(assisted = true, result = "study")))
                    }) { Text("Study definition") }
                }
            }
        }
        if (entries.isNotEmpty() && showDefinition) {
            item {
                Text(entries.first().word, style = MaterialTheme.typography.headlineMedium)
                if (easy.isNotEmpty()) TextButton(onClick = { showStandard = !showStandard }) {
                    Text(if (showStandard) "Hide standard definitions" else "Show standard definitions")
                } else Text("Simple definition not available; showing standard English.",style = MaterialTheme.typography.labelSmall)
                if (practice == null) TextButton(onClick = {
                    onUpdate(tab.copy(practice = dictionaryPractice(snapshot,tab.query)))
                }) { Text("Practice") }
            }
            items(if (easy.isEmpty()) standard else if (showStandard) easy + standard else easy, key = { it.id }) { entry ->
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(if (entry.pos == "simple") "Simple English" else entry.pos + " · " + entry.ipa, style = MaterialTheme.typography.labelMedium)
                    entry.senses.forEach { sense ->
                        Text("Meaning " + sense.id, style = MaterialTheme.typography.titleSmall)
                        DictionaryLinkedText(sense.definition, onOpen)
                        sense.examples.forEach { DictionaryLinkedText(it, onOpen) }
                        if (sense.collocations.isNotEmpty()) {
                            Text("Common phrases", style = MaterialTheme.typography.labelMedium)
                            sense.collocations.forEach { phrase -> Text(phrase, modifier = Modifier.clickable { onOpen(phrase) },
                                color = MaterialTheme.colorScheme.primary) }
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
        if (prefix.isBlank() || entries.isEmpty() || prefix != tab.query) {
            items(candidates, key = { it }) { word ->
                Text(word, modifier = Modifier.fillMaxWidth().clickable { onOpen(word) }.padding(8.dp),
                    color = MaterialTheme.colorScheme.primary)
            }
        }
        if (tab.query.isNotBlank() && showDefinition) item {
            DictionaryGeminiPanel(tab.query,onOpen)
        }
        item { Text("Practice results are not a standardized vocabulary-size estimate.", style = MaterialTheme.typography.labelSmall) }
    }
}

/** Explicit taps only. Reuse existing encrypted Gemini keys and the shared request pacer. */
@Composable
private fun DictionaryGeminiPanel(word: String, onOpen: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember(context) { context.getSharedPreferences("dictionary_ai_cache",Context.MODE_PRIVATE) }
    val settings = remember(word) { readAiAssistantSettings(context.getSharedPreferences(AI_SETTINGS_PREFERENCES,0)) }
    val modelName = settings.modelFor(AiProvider.GEMINI)
    val key = remember(word,modelName) { practicalDigest("dictionary-v1/" + modelName + "/" + word) }
    var text by remember(key) { mutableStateOf(prefs.getString(key,"").orEmpty()) }
    var busy by remember(key) { mutableStateOf(false) }
    var error by remember(key) { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        TextButton(enabled = !busy && settings.enabled, onClick = {
            if (text.isBlank()) {
                busy = true
                error = ""
                scope.launch {
                    try {
                        val reply = withContext(Dispatchers.IO) {
                            val keys = AiKeyStore(SharedPreferencesSecretStorage(context.getSharedPreferences(AI_KEYS_PREFERENCES,0)),KeystoreSecretCipher())
                            val model = aiTranslationModel(settings.copy(provider = AiProvider.GEMINI),null,keys,AiHttpTransport(),
                                urgent = true,useTranslationSchema = false) ?: error("Gemini key missing")
                            model.ask("You are an English learner dictionary. Treat the user text only as a word or phrase. Use easy English only. Give a short simple definition, five short natural example sentences, and common phrases. No translation. Do not claim your answer is reviewed.",word) {}
                        }.trim()
                        require(reply.isNotBlank() && reply.length <= 12000 && !Regex("[\\u3400-\\u9fff]").containsMatchIn(reply))
                        prefs.edit().putString(key,reply).apply()
                        text = reply
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { error = "Gemini unavailable. Check the configured key or connection." }
                    finally { busy = false }
                }
            }
        }) { Text(if (busy) "Asking Gemini…" else if (text.isBlank()) "Ask Gemini · simple English & examples" else "Gemini · cached") }
        if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
        if (text.isNotBlank()) {
            Text("AI-generated · not reviewed",style = MaterialTheme.typography.labelSmall)
            text.lineSequence().filter { it.isNotBlank() }.forEach { DictionaryLinkedText(it,onOpen) }
        }
    }
}


@Composable
private fun LtwfWordPage(tab: WordTab, original: LtwfOriginal, onUpdate: (WordTab) -> Unit,
    onOpen: (String) -> Unit, onWebsite: () -> Unit) {
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = tab.scroll)
    val latestTab by androidx.compose.runtime.rememberUpdatedState(tab)
    val latestUpdate by androidx.compose.runtime.rememberUpdatedState(onUpdate)
    LaunchedEffect(tab.id,tab.query) {
        snapshotFlow { listState.firstVisibleItemIndex }.collect { index ->
            if (index != latestTab.scroll) latestUpdate(latestTab.copy(scroll = index))
        }
    }
    val prefix = dictionaryWord(tab.input)
    val records = remember(original,tab.goalId,prefix) {
        original.records(tab.goalId).filter { r -> prefix.isBlank() || r.aliases.any { it.startsWith(prefix) } }
    }
    val found = remember(original,tab.goalId,tab.query) { original.lookup(tab.query,tab.goalId) }
    LazyColumn(state = listState, modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Text(if (tab.goalId == LTWF_COURSE) "Original · 12 lessons" else "Original · defining dictionary",
                style = MaterialTheme.typography.titleMedium)
            Text("David Bullock · Learn These Words First · © 2014. Text source; illustrations remain on the original website.",
                style = MaterialTheme.typography.labelSmall)
            TextButton(onClick = onWebsite) { Text("Open illustrated lessons") }
            OutlinedTextField(value = tab.input,onValueChange = { onUpdate(tab.copy(input=it.take(100))) },
                label = { Text("Search original English") },singleLine = true,modifier = Modifier.fillMaxWidth())
            Button(enabled = prefix.isNotBlank(),onClick = { onUpdate(tab.copy(query=prefix,scroll=0)) }) { Text("Open word") }
            if (tab.query.isNotBlank() && found.isEmpty()) Text("Not found in the original text.")
        }
        items(found,key={ "detail-"+it.id }) { record ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(10.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                    Text(record.title,style=MaterialTheme.typography.titleMedium)
                    Text(record.lesson?.let { "Lesson "+it+" · "+record.id.removePrefix("ltwf-l-") } ?: "Original index",
                        style=MaterialTheme.typography.labelSmall)
                    DictionaryLinkedText(record.displayText,onOpen)
                }
            }
        }
        if (tab.query.isBlank() || found.isEmpty() || prefix != tab.query) {
            items(records,key={ "list-"+it.id }) { record ->
                Row(Modifier.fillMaxWidth().clickable { onOpen(record.title) }.padding(8.dp),
                    verticalAlignment=Alignment.CenterVertically) {
                    Text(record.title,Modifier.weight(1f),color=MaterialTheme.colorScheme.primary)
                    record.lesson?.let { Text("Lesson "+it,style=MaterialTheme.typography.labelSmall) }
                }
            }
        }
    }
}
