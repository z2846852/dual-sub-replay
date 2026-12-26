package com.kienhoang.dualsubreplay.listening

import android.content.Context
import android.util.AtomicFile
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.kienhoang.dualsubreplay.data.ImmersionDay
import com.kienhoang.dualsubreplay.ui.CheckForUpdatesRow
import com.kienhoang.dualsubreplay.ui.AppLanguageButton
import com.kienhoang.dualsubreplay.ui.DrawerFooter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A derived snapshot, never the canonical learning history. Safe to rebuild if absent. */
private class EnglishHomeCalendarFile(context: Context) {
    private val file = AtomicFile(File(context.filesDir, "english-home-calendar-v1.json"))
    fun read(): List<OverviewDay> = runCatching {
        val rows = JSONArray(file.openRead().bufferedReader(Charsets.UTF_8).use { it.readText() })
        require(rows.length() in 1..366)
        fun strings(row: JSONObject, key: String): Set<String> {
            val array = row.getJSONArray(key)
            return (0 until array.length()).map { array.getString(it) }.toSet()
        }
        (0 until rows.length()).map { i ->
            val row = rows.getJSONObject(i)
            val date = row.getString("date")
            java.time.LocalDate.parse(date)
            OverviewDay(date, strings(row,"recall"), row.getInt("checks"), row.getInt("passes"),
                strings(row,"weakness"), strings(row,"retests"), row.getInt("raw"),
                strings(row,"vocabulary"), strings(row,"review"))
        }
    }.getOrDefault(emptyList())
    fun save(days: List<OverviewDay>) {
        val data = JSONArray(days.map { row ->
            JSONObject().put("date",row.date).put("recall",JSONArray(row.practicedIds.toList()))
                .put("checks",row.independentChecks).put("passes",row.independentPasses)
                .put("weakness",JSONArray(row.weaknessIds.toList())).put("retests",JSONArray(row.retestIds.toList()))
                .put("raw",row.rawCount).put("vocabulary",JSONArray(row.vocabularyIds.toList()))
                .put("review",JSONArray(row.reviewActivityIds.toList()))
        })
        val stream = file.startWrite()
        try {
            stream.write(data.toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(stream)
        } catch (e: Exception) { file.failWrite(stream); throw e }
    }
}

@Composable
internal fun EnglishHomeScreen(
    store: ListeningStore?, immersionDays: List<ImmersionDay>, storeError: Boolean,
    onRetry: () -> Unit, onVocabulary: () -> Unit, onRecall: () -> Unit, onReview: () -> Unit,
    onDetails: () -> Unit, onVideo: () -> Unit, onVideoStats: () -> Unit,
    onSettings: () -> Unit, onTranslate: () -> Unit,
    onCoreLesson: () -> Unit = onVocabulary,
    onFeatureUsage: () -> Unit = {},
) {
    val context = LocalContext.current.applicationContext
    val cache = remember(context) { EnglishHomeCalendarFile(context) }
    var rows by remember { mutableStateOf<List<OverviewDay>>(emptyList()) }
    var current by remember { mutableStateOf(false) }
    var assessmentOpen by remember { mutableStateOf(false) }
    var pronunciationOpen by remember { mutableStateOf(false) }
    LaunchedEffect(cache, store) {
        if (rows.isEmpty()) rows = withContext(Dispatchers.IO) { cache.read() }
        if (store != null) store.state.collectLatest {
            val result = withContext(Dispatchers.IO) {
                val days = store.homeCalendar()
                runCatching { cache.save(days) }
                days
            }
            rows = result
            current = true
        }
    }
    val days = remember(rows, immersionDays) { rows.withVideoActivity(immersionDays) }
    val today = days.lastOrNull()?.takeIf {
        it.date == java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).toString()
    }
    Scaffold(topBar = {
        Surface {
            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                Row(Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text("English · 学习总览", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    TextButton(onClick = onSettings, modifier = Modifier.testTag("home_settings")) { Text("设置") }
                }
                // Global app update is available even when the English database is still loading.
                CheckForUpdatesRow(onOpen = {})
            }
        }
    }) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding).padding(horizontal = 12.dp).testTag("english_root_home"),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    HomeTile("词汇", today?.vocabularyIds?.size?.let { "$it 词" } ?: "—", Modifier.weight(1f).testTag("dictionary_goals_open"), onVocabulary)
                    HomeTile("听力复述", today?.practicedIds?.size?.let { "$it 句" } ?: "—", Modifier.weight(1f).testTag("home_recall"), onRecall)
                    HomeTile("复习", today?.calendarCounts()?.get(2)?.let { "$it 项" } ?: "—", Modifier.weight(1f).testTag("home_review"), onReview)
                    HomeTile("Replay", today?.let { videoStudyTime(it.videoMs) } ?: "—", Modifier.weight(1f).testTag("home_video"), onVideo)
                }
            }
            item {
                Button(onClick = onCoreLesson, modifier = Modifier.fillMaxWidth().testTag("home_core360_lesson")) {
                    Text("360 高频词 · 开始 / 继续训练")
                }
            }
            item {
                Button(onClick = { pronunciationOpen = true }, modifier = Modifier.fillMaxWidth().testTag("pronunciation_pool_open")) {
                    Text("发音消消乐 · 单词 / 句子 / 短语")
                }
            }
            item {
                OutlinedButton(onClick = { assessmentOpen = true },
                    modifier = Modifier.fillMaxWidth().testTag("cefr_assessment_open")) {
                    Text("CEFR 能力测评 · 听 / 说 / 读 / 写 + 词汇 CAT（试用）")
                }
            }
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Text("学习日历", style = MaterialTheme.typography.titleMedium)
                            TextButton(onClick = onFeatureUsage, modifier = Modifier.testTag("replay_feature_usage_open")) {
                                Text("功能使用统计")
                            }
                        }
                        if (days.isEmpty()) {
                            Text(if (storeError) "本地记录读取失败" else "正在读取本地日历…", style = MaterialTheme.typography.bodySmall)
                        } else {
                            ReplayPracticeCalendar(days)
                            if (!current) Text("上次本地快照 · 正在更新", style = MaterialTheme.typography.labelSmall)
                        }
                        if (storeError) TextButton(onClick = onRetry) { Text("重试读取") }
                    }
                }
            }
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("学习入口", style = MaterialTheme.typography.titleMedium)
                        Button(onClick = onVocabulary, modifier = Modifier.fillMaxWidth()) { Text("词汇 · 360 / 1000 / 3000 / 8000") }
                        OutlinedButton(onClick = onRecall, modifier = Modifier.fillMaxWidth()) { Text("听力复述 · 剧情与日常台词") }
                        OutlinedButton(onClick = onReview, modifier = Modifier.fillMaxWidth()) { Text("复习与专项") }
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = onDetails) { Text("详细统计 / 同步") }
                            TextButton(onClick = onVideoStats) { Text("视频统计") }
                            TextButton(onClick = onTranslate) { Text("翻译") }
                        }
                    }
                }
            }
            item {
                Card(Modifier.fillMaxWidth().testTag("home_app_management")) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("应用管理", style = MaterialTheme.typography.titleMedium)
                        AppLanguageButton()
                        DrawerFooter(showUpdate = false)
                    }
                }
            }
        }
    }
    if (pronunciationOpen) PronunciationPoolDialog(onClose = { pronunciationOpen = false })
    if (assessmentOpen) {
        CefrAssessmentScreen(onClose = { assessmentOpen = false },
            onSaveRaw = { prompt, text ->
                store?.addSpeakingRaw(
                    PracticalTopic("cefr-speaking-trial", "CEFR 测评", prompt, "", emptyList()), text
                ) ?: false
            })
    }
}

@Composable
private fun HomeTile(title: String, status: String, modifier: Modifier, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
        Column(Modifier.padding(7.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1)
            Text(status, style = MaterialTheme.typography.labelSmall, maxLines = 1)
        }
    }
}
