package com.kienhoang.dualsubreplay.listening

import android.content.Context
import android.content.Intent
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.util.Locale
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Independent, deliberately uncalibrated trial. No mutation of 360-word, FSRS,
 * recall, reading or existing learning state. CEFR labels describe tasks, NOT a
 * certified learner level. Only a deliberate Raw action uses the existing inbox.
 */
private data class CatWord(
    val id: String, val word: String, val options: List<String>,
    val correct: Int, val difficulty: Double, val discrimination: Double = 1.2,
)

private data class TrialTask(
    val id: String, val skill: String, val level: String,
    val passage: String, val question: String,
    val choices: List<String>, val correct: Int,
)

private object CefrTrialBank {
    // Provisional hand-ordered word difficulty. NEVER pass these off as fitted IRT parameters.
    val words = listOf(
        CatWord("home", "home", listOf("a place where you live", "a kind of ticket", "a wild bird", "a small tool"), 0, -2.7),
        CatWord("school", "school", listOf("a meal", "a place to learn", "a kind of weather", "a payment"), 1, -2.4),
        CatWord("borrow", "borrow", listOf("to buy forever", "to take temporarily and return", "to run quickly", "to explain"), 1, -1.8),
        CatWord("receipt", "receipt", listOf("a document showing payment", "a small boat", "a public speech", "a type of plant"), 0, -1.3),
        CatWord("ordinary", "ordinary", listOf("unusually valuable", "common or normal", "not yet finished", "very dangerous"), 1, -0.9),
        CatWord("reliable", "reliable", listOf("easy to break", "likely to be trusted", "extremely small", "full of color"), 1, -0.5),
        CatWord("reluctant", "reluctant", listOf("unwilling or hesitant", "very energetic", "already repaired", "completely unknown"), 0, 0.0),
        CatWord("ambiguous", "ambiguous", listOf("easy to measure", "having more than one possible meaning", "being officially approved", "extremely expensive"), 1, 0.3),
        CatWord("mitigate", "mitigate", listOf("to make less severe", "to count again", "to refuse a gift", "to make public"), 0, 0.8),
        CatWord("obsolete", "obsolete", listOf("no longer useful or current", "not yet released", "made by hand", "extremely accurate"), 0, 1.1),
        CatWord("contingent", "contingent", listOf("certain to happen", "dependent on a condition", "already completed", "without any cost"), 1, 1.5),
        CatWord("counterproductive", "counterproductive", listOf("causing the opposite of the intended result", "easy to replace", "needing fewer workers", "produced by a machine"), 0, 2.1),
        CatWord("ubiquitous", "ubiquitous", listOf("found nearly everywhere", "impossible to repair", "very brief", "legally required"), 0, 2.4),
        CatWord("inadvertent", "inadvertent", listOf("done intentionally", "not intended", "very expensive", "made in advance"), 1, 2.6),
    )
    val listening = listOf(
        TrialTask("l-a1", "listening", "A1", "The bus leaves at nine. Please meet me at the station at eight thirty.",
            "When should you meet?", listOf("At eight thirty", "At nine thirty", "At ten"), 0),
        TrialTask("l-a2", "listening", "A2", "I booked a table for six, but our train is late. Could we move it to seven thirty?",
            "What does the speaker want?", listOf("Cancel the meal", "Change the reservation time", "Book a train"), 1),
        TrialTask("l-b1", "listening", "B1", "The update fixed the crash for most users. However, a few older phones still have problems, so the team will delay the full release.",
            "Why is the full release delayed?", listOf("The phones are too expensive", "Some older devices still fail", "The team lost its code"), 1),
        TrialTask("l-b2", "listening", "B2", "Although remote work reduced commuting costs, several teams struggled to share informal knowledge. The company now requires two office days, while allowing exceptions for employees with long journeys.",
            "What trade-off is described?", listOf("Lower travel cost versus informal collaboration", "Salary versus annual leave", "Hardware performance versus electricity"), 0),
    )
    val reading = listOf(
        TrialTask("r-a1", "reading", "A1", "The museum opens at ten. Tickets cost five pounds. Children under six enter free.",
            "Who can enter without paying?", listOf("All visitors", "Children younger than six", "People arriving at ten"), 1),
        TrialTask("r-a2", "reading", "A2", "A: I ordered a blue jacket, but I received a black one. B: We can exchange it, or refund you if the blue size is unavailable.",
            "What can the customer do if blue is unavailable?", listOf("Ask for a refund", "Pay twice", "Wait outside"), 0),
        TrialTask("r-b1", "reading", "B1", "Our team planned to finish on Friday. The new test revealed a memory leak, so we postponed the release. This costs us two days but avoids shipping an unstable update.",
            "Why does the team accept the delay?", listOf("To avoid releasing a known defect", "Because no one works on Friday", "To change the product name"), 0),
        TrialTask("r-b2", "reading", "B2", "A survey found that most staff liked the training, yet their performance barely changed. The researchers caution that satisfaction is not a reliable substitute for measuring whether new skills are used at work.",
            "What limitation do the researchers emphasize?", listOf("All training is ineffective", "Enjoying a course does not demonstrate improved work performance", "Surveys cannot collect opinions"), 1),
    )
    val recall = listOf(
        "I need to change my reservation because my train is late.",
        "The app works on my phone, but it crashes when my friend opens it."
    )
    val speakingPrompt = "Tell a friend about a problem you solved recently. What happened, what did you try, and what was the result?"
    val writingPrompt = "Write a short message to a hotel: your arrival is delayed and you would like to keep your reservation."
}

/** Approximate 3PL posterior with a 25% guessing floor for four-choice vocabulary items. */
private object TrialCat {
    private val grid = (-30..30).map { it / 10.0 }
    private fun probability(q: CatWord, theta: Double): Double =
        0.25 + 0.75 / (1.0 + exp(-q.discrimination * (theta - q.difficulty)))
    private fun weights(results: Map<String, Boolean>): List<Double> {
        val logW = grid.map { theta ->
            -theta * theta / 2.0 + results.entries.sumOf { (id, right) ->
                val q = CefrTrialBank.words.firstOrNull { it.id == id } ?: return@sumOf 0.0
                val p = probability(q, theta).coerceIn(0.00001, 0.99999)
                ln(if (right) p else 1.0 - p)
            }
        }
        val offset = logW.maxOrNull() ?: 0.0
        val unscaled = logW.map { exp(it - offset) }
        val sum = unscaled.sum().coerceAtLeast(1e-12)
        return unscaled.map { it / sum }
    }
    fun estimate(results: Map<String, Boolean>): Pair<Double, Double> {
        val w = weights(results)
        val mean = grid.indices.sumOf { grid[it] * w[it] }
        val variance = grid.indices.sumOf { (grid[it] - mean) * (grid[it] - mean) * w[it] }
        return mean to sqrt(variance.coerceAtLeast(0.0))
    }
    fun next(results: Map<String, Boolean>): CatWord? {
        if (results.size >= 12) return null
        val w = weights(results)
        return CefrTrialBank.words.filterNot { it.id in results }.maxByOrNull { q ->
            val expected = grid.indices.sumOf { w[it] * probability(q, grid[it]) }
            // Expected variance of a Bernoulli response (information proxy).
            val responseVariance = grid.indices.sumOf { w[it] *
                (probability(q, grid[it]) - expected) * (probability(q, grid[it]) - expected) }
            responseVariance
        }
    }
}

private object TrialHistory {
    private const val PREFS = "cefr_assessment_trial_v1"
    fun read(context: Context): List<JSONObject> = runCatching {
        val a = JSONArray(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("sessions", "[]"))
        (0 until a.length()).map { a.getJSONObject(it) }
    }.getOrDefault(emptyList())
    fun save(context: Context, session: JSONObject): List<JSONObject> {
        val previous = read(context)
        val updated = (listOf(session) + previous).take(30)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("sessions", JSONArray(updated).toString()).apply()
        return updated
    }
}

@Composable
internal fun CefrAssessmentScreen(
    onClose: () -> Unit,
    onSaveRaw: (String, String) -> Boolean,
) {
    val context = LocalContext.current
    var mode by remember { mutableStateOf("intro") }
    var words by remember { mutableStateOf<Map<String, Boolean>>(emptyMap()) }
    var choices by remember { mutableStateOf<Map<String, Int>>(emptyMap()) }
    var heard by remember { mutableStateOf<Set<String>>(emptySet()) }
    var recallDrafts by remember { mutableStateOf(mapOf<Int, String>()) }
    var recalls by remember { mutableStateOf<Map<Int, String>>(emptyMap()) }
    var speakingRaw by remember { mutableStateOf("") }
    var speechRecorded by remember { mutableStateOf(false) }
    var rawStored by remember { mutableStateOf(false) }
    var writing by remember { mutableStateOf("") }
    var written by remember { mutableStateOf(false) }
    var archived by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf(TrialHistory.read(context)) }
    var ttsReady by remember { mutableStateOf(false) }
    val tts = remember(context) { TextToSpeech(context) { status -> ttsReady = status == TextToSpeech.SUCCESS } }
    LaunchedEffect(ttsReady) { if (ttsReady) tts.language = Locale.US }
    DisposableEffect(tts) { onDispose { tts.stop(); tts.shutdown() } }
    val recognizer = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            @Suppress("DEPRECATION")
            val text = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (!text.isNullOrBlank()) { speakingRaw = text; speechRecorded = true; rawStored = false }
        }
    }
    fun play(text: String) {
        if (ttsReady) tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "cefr-" + System.nanoTime())
    }
    fun recordSession() {
        if (archived) return
        val session = JSONObject().put("timestamp", Instant.now().toString())
            .put("vocabulary", JSONObject().apply { words.forEach { (id, pass) -> put(id, pass) } })
            .put("objective", JSONObject().apply { choices.forEach { (id, choice) -> put(id, choice) } })
            .put("recall", JSONArray(CefrTrialBank.recall.indices.map { i ->
                JSONObject().put("prompt", CefrTrialBank.recall[i]).put("raw", recalls[i].orEmpty())
            }))
            .put("speaking_raw", speakingRaw)
            .put("speaking_origin", if (speechRecorded) "android_asr_first_hypothesis" else "typed")
            .put("speaking_sent_to_raw", rawStored)
            .put("writing_raw", if (written) writing else "")
            .put("calibration", "UNCALIBRATED_TRIAL")
        history = TrialHistory.save(context, session)
        archived = true
        mode = "result"
    }
    val nextWord = remember(words) { TrialCat.next(words) }
    val estimation = remember(words) { TrialCat.estimate(words) }
    val objectiveTasks = CefrTrialBank.listening + CefrTrialBank.reading
    val correct = objectiveTasks.count { choices[it.id] == it.correct }
    val total = objectiveTasks.count { it.id in choices }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Scaffold(topBar = {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
                    Text("CEFR · 能力测评（试用）", modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = { tts.stop(); onClose() }) { Text("返回") }
                }
            }) { inset ->
                LazyColumn(Modifier.fillMaxSize().padding(inset).padding(horizontal = 12.dp).testTag("cefr_assessment"),
                    verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                    item {
                        Text("独立测评，不改 360 词、复习、FSRS 或学习记录。任务难度 A1–B2 是题目初标，不等于你的 CEFR 等级。",
                            style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { mode = "intro"; tts.stop() }) { Text("返回测评导航") }
                    }
                    when (mode) {
                        "intro" -> {
                            item { Text("选择一项试测", style = MaterialTheme.typography.titleLarge) }
                            item {
                                Card { Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    listOf(
                                        "vocab" to "词汇 CAT · 自适应四选一",
                                        "listening" to "纯听理解 · 不显示原文",
                                        "recall" to "纯听复述 · 保留原始回答",
                                        "reading" to "阅读理解 · 真实任务",
                                        "speaking" to "纯说 Raw · 语音转写",
                                        "writing" to "写作任务 · 独立试测",
                                        "result" to "证据与历史记录"
                                    ).forEach { (id, label) ->
                                        OutlinedButton(onClick = { mode = id }, modifier = Modifier.fillMaxWidth()) { Text(label) }
                                    }
                                } }
                            }
                            item { Button(onClick = ::recordSession, enabled = !archived,
                                modifier = Modifier.fillMaxWidth()) { Text(if (archived) "本轮已保存" else "结束本轮并保存本地记录") } }
                        }
                        "vocab" -> {
                            item { Text("词汇 CAT · " + words.size + "/12", style = MaterialTheme.typography.titleLarge) }
                            item { Text("根据答题记录选择下一题。题目难度未经真实考生校准，θ 和误差只用于观察算法，不是实际词汇量或 CEFR 认证。") }
                            if (nextWord != null) {
                                item {
                                    Card { Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text(nextWord.word, style = MaterialTheme.typography.headlineMedium)
                                        Text("Choose the closest meaning.")
                                        nextWord.options.forEachIndexed { i, option ->
                                            OutlinedButton(onClick = { words = words + (nextWord.id to (i == nextWord.correct)) },
                                                modifier = Modifier.fillMaxWidth()) { Text(option) }
                                        }
                                    } }
                                }
                            } else item { Text("本轮词汇 CAT 已达到 12 题上限。") }
                            item { Text("模型示例能力 θ：" + "%.2f".format(Locale.US, estimation.first) +
                                " · 模型标准差：" + "%.2f".format(Locale.US, estimation.second)) }
                        }
                        "listening", "reading" -> {
                            val audio = mode == "listening"
                            val tasks = if (audio) CefrTrialBank.listening else CefrTrialBank.reading
                            item { Text(if (audio) "纯听理解" else "阅读理解", style = MaterialTheme.typography.titleLarge) }
                            tasks.forEach { task ->
                                item(key = task.id) {
                                    val answered = choices[task.id]
                                    Card { Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                        Text(task.level + " · " + task.id, style = MaterialTheme.typography.titleMedium)
                                        if (audio) {
                                            Button(onClick = { heard = heard + task.id; play(task.passage) },
                                                enabled = ttsReady) { Text("播放 / 重听（只听，不看原文）") }
                                            if (!ttsReady) Text("等待系统英语 TTS；没有可用语音引擎时此题不可测。")
                                        } else Text(task.passage)
                                        if (!audio || task.id in heard || answered != null) {
                                            Text(task.question)
                                            task.choices.forEachIndexed { i, option ->
                                                OutlinedButton(onClick = { choices = choices + (task.id to i) },
                                                    enabled = answered == null, modifier = Modifier.fillMaxWidth()) { Text(option) }
                                            }
                                        }
                                        if (answered != null) {
                                            Text(if (answered == task.correct) "本题通过" else "本题未通过")
                                            if (audio) Text("原文：" + task.passage)
                                            Text("正确答案：" + task.choices[task.correct])
                                        }
                                    } }
                                }
                            }
                        }
                        "recall" -> {
                            item { Text("纯听复述", style = MaterialTheme.typography.titleLarge) }
                            item { Text("先听，再用自己的话复述。原文在提交后才展示；不自动以字面相似度评分。") }
                            CefrTrialBank.recall.forEachIndexed { i, passage ->
                                item(key = "recall-" + i) {
                                    val submitted = recalls[i]
                                    Card { Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text("复述 " + (i + 1))
                                        Button(onClick = { play(passage) }, enabled = ttsReady) { Text("盲听句子") }
                                        if (submitted == null) {
                                            OutlinedTextField(value = recallDrafts[i].orEmpty(),
                                                onValueChange = { recallDrafts = recallDrafts + (i to it.take(3000)) },
                                                label = { Text("复述原话（可用键盘语音输入）") }, modifier = Modifier.fillMaxWidth())
                                            Button(onClick = { recalls = recalls + (i to recallDrafts[i].orEmpty()) },
                                                enabled = !recallDrafts[i].isNullOrBlank()) { Text("保存复述，显示原文") }
                                        } else {
                                            Text("Raw：" + submitted)
                                            Text("参考原文：" + passage)
                                            Text("该项保留证据，暂不自动判定 CEFR 等级。")
                                        }
                                    } }
                                }
                            }
                        }
                        "speaking" -> {
                            item { Text("纯说 · Raw", style = MaterialTheme.typography.titleLarge) }
                            item { Text(CefrTrialBank.speakingPrompt) }
                            item {
                                Button(onClick = {
                                    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
                                        putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak freely in English")
                                    }
                                    runCatching { recognizer.launch(intent) }
                                }, modifier = Modifier.fillMaxWidth()) { Text("开始自由说话（系统语音识别）") }
                            }
                            item {
                                OutlinedTextField(value = speakingRaw,
                                    onValueChange = { speakingRaw = it.take(5000); speechRecorded = false; rawStored = false },
                                    label = { Text("Raw 原始转写（可直接输入）") },
                                    modifier = Modifier.fillMaxWidth(), minLines = 4)
                                Text("系统 ASR 结果不是原始音频，不据此给口音/发音评分。暂不保存音频。")
                            }
                            item {
                                Button(enabled = speakingRaw.isNotBlank() && !rawStored,
                                    onClick = { rawStored = onSaveRaw(CefrTrialBank.speakingPrompt, speakingRaw) },
                                    modifier = Modifier.fillMaxWidth()) { Text(if (rawStored) "已存 Raw" else "保存到现有 Raw 待 AI 审核队列") }
                                if (rawStored) Text("原文已交给现有 Raw 本地记录；由原有审核/同步流程处理，AI 分析未自动生成。")
                            }
                        }
                        "writing" -> {
                            item { Text("写作 · 独立测评", style = MaterialTheme.typography.titleLarge) }
                            item { Text(CefrTrialBank.writingPrompt) }
                            item {
                                OutlinedTextField(value = writing, onValueChange = { writing = it.take(5000); written = false },
                                    label = { Text("English response") }, minLines = 5, modifier = Modifier.fillMaxWidth())
                                Button(onClick = { written = true }, enabled = writing.isNotBlank()) { Text("保留原始回答") }
                                Text(if (written) "本轮写作证据已记录，结束本轮时存档；没有自动 AI 评分。" else
                                    "写作只在本独立测评中出现，不增加旧学习模块的拼写要求。")
                            }
                        }
                        "result" -> {
                            item { Text("本轮证据", style = MaterialTheme.typography.titleLarge) }
                            item { Text("词汇 CAT：" + words.size + " 题；示例 θ=" +
                                "%.2f".format(Locale.US, estimation.first) + "，σ=" +
                                "%.2f".format(Locale.US, estimation.second)) }
                            item { Text("听读客观任务：" + correct + "/" + total + "；纯听复述：" +
                                recalls.size + "/" + CefrTrialBank.recall.size + "；口语 Raw：" +
                                if (speakingRaw.isNotBlank()) "已录入" else "未录入") }
                            item { Text("写作：" + if (written) "已记录" else "未记录") }
                            item { Text("A1 / A2 / B1 / B2 / C1 / C2：暂不判级。题量、题目校准及口语评价均不足；通过某等级的一题不等于达到该等级。") }
                            item { Button(onClick = ::recordSession, enabled = !archived,
                                modifier = Modifier.fillMaxWidth()) { Text(if (archived) "已存档" else "保存本轮") } }
                            item { Text("本机历史：" + history.size + " 次（最多保留 30 次，不自动上传）") }
                            history.take(8).forEach { row ->
                                item {
                                    Text(row.optString("timestamp") + " · 词汇 " +
                                        (row.optJSONObject("vocabulary")?.length() ?: 0) + " 题 · 听读 " +
                                        (row.optJSONObject("objective")?.length() ?: 0) + " 题",
                                        style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
