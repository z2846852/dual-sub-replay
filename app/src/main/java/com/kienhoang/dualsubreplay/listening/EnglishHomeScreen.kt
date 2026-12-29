package com.kienhoang.dualsubreplay.listening

import android.content.Context
import android.util.AtomicFile
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.Alignment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.time.LocalDate
import androidx.compose.foundation.shape.RoundedCornerShape
import kotlinx.coroutines.delay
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
    onOpenPronunciation: (() -> Unit)? = null,
) {
    val context = LocalContext.current.applicationContext
    val cache = remember(context) { EnglishHomeCalendarFile(context) }
    var rows by remember { mutableStateOf<List<OverviewDay>>(emptyList()) }
    var current by remember { mutableStateOf(false) }
    var pronunciationIds by remember { mutableStateOf<Map<LocalDate, Set<String>>?>(null) }
    var practiceReadError by remember { mutableStateOf(false) }
    var assessmentOpen by remember { mutableStateOf(false) }
    var pronunciationOpen by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val goalPrefs = remember(context) { context.getSharedPreferences("english_daily_practice_v1", Context.MODE_PRIVATE) }
    var target by remember(goalPrefs) { mutableIntStateOf(goalPrefs.getInt("target_count", 10).coerceIn(1, 100)) }
    val zone = OverviewStats.learningZone
    var date by remember { mutableStateOf(LocalDate.now(zone)) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var refreshGeneration by remember { mutableIntStateOf(0) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                date = LocalDate.now(zone)
                refreshGeneration++
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(zone) {
        while (true) {
            date = LocalDate.now(zone)
            delay(60_000L)
        }
    }
    LaunchedEffect(cache, store, pronunciationOpen, date, refreshGeneration) {
        if (rows.isEmpty()) rows = withContext(Dispatchers.IO) { cache.read() }
        if (store != null) store.state.collectLatest {
            val result = withContext(Dispatchers.IO) {
                try {
                    val days = store.homeCalendar().withCore360CompletionEvidence(readCore360CompletionEvidence(context))
                    runCatching { cache.save(days) }
                    val recorded = DailyPronunciationActivity.read(context)
                    days to recorded
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) { null }
            }
            if (result == null) {
                // A failed read is not an empty day; keep the last visual snapshot but
                // don't report an invented zero, check-in or goal.
                current = false
                practiceReadError = true
            } else {
                rows = result.first
                pronunciationIds = result.second
                current = true
                practiceReadError = false
            }
        }
    }
    val days = remember(rows, immersionDays) { rows.withVideoActivity(immersionDays) }
    val today = days.lastOrNull()?.takeIf { current && it.date == date.toString() }
    // Cached days can draw the old calendar immediately. Only a current source read
    // should declare today's practice count or award a check-in.
    val daily = remember(rows, current, date, target, pronunciationIds) {
        val recorded = pronunciationIds
        if (!current || rows.lastOrNull()?.date != date.toString() || recorded == null) null
        else DailyPracticeProgress.from(rows, date, target, pronunciationIds = recorded)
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
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 12.dp).testTag("english_root_home"),
            state = listState,
            contentPadding = PaddingValues(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "daily_practice") {
                DailyPracticeCard(daily, target, storeError || practiceReadError, onTarget = { selected ->
                    target = selected
                    goalPrefs.edit().putInt("target_count", selected).apply()
                }, onRetry = { if (storeError) onRetry() else refreshGeneration++ })
            }
            item(key = "primary_practice") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("开始练习", style = MaterialTheme.typography.titleMedium)
                    Button(
                        onClick = onCoreLesson,
                        modifier = Modifier.fillMaxWidth().testTag("home_core360_lesson"),
                        shape = RoundedCornerShape(16.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text("360 高频词", style = MaterialTheme.typography.titleMedium)
                            Text("从上次练习的位置继续", style = MaterialTheme.typography.labelMedium)
                        }
                        Text("继续 ›", style = MaterialTheme.typography.labelLarge)
                    }
                    OutlinedButton(
                        onClick = { if (onOpenPronunciation == null) pronunciationOpen = true else onOpenPronunciation() },
                        modifier = Modifier.fillMaxWidth().testTag("pronunciation_pool_open"),
                        shape = RoundedCornerShape(16.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text("发音消消乐", style = MaterialTheme.typography.titleMedium)
                            Text("从总览选题，练未录或需要重读的发音", style = MaterialTheme.typography.labelMedium)
                        }
                        Text("看总览 ›", style = MaterialTheme.typography.labelLarge)
                    }
                    SpokenJournalHome(context, store, refreshGeneration)
                }
            }
            item(key = "quick_tools") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("更多练习", style = MaterialTheme.typography.titleMedium)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        HomeTile("词汇库", today?.vocabularyIds?.size?.let { "$it 词" } ?: "—", Modifier.weight(1f).testTag("dictionary_goals_open"), onVocabulary)
                        HomeTile("听力复述", today?.practicedIds?.size?.let { "$it 句" } ?: "—", Modifier.weight(1f).testTag("home_recall"), onRecall)
                        HomeTile("复习专项", today?.calendarCounts()?.get(2)?.let { "$it 项" } ?: "—", Modifier.weight(1f).testTag("home_review"), onReview)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        HomeTile("视频 Replay", today?.let { videoStudyTime(it.videoMs) } ?: "视频与字幕", Modifier.weight(1f).testTag("home_video"), onVideo)
                        HomeTile("翻译", "双语工具", Modifier.weight(1f), onTranslate)
                    }
                }
            }
            item(key = "reminder") {
                DailyPracticeReminderSetting()
            }
            item(key = "calendar") {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically) {
                            Text("学习日历", style = MaterialTheme.typography.titleMedium)
                            TextButton(onClick = onFeatureUsage, modifier = Modifier.testTag("replay_feature_usage_open")) {
                                Text("功能使用统计")
                            }
                        }
                        if (days.isEmpty()) {
                            Text(if (storeError || practiceReadError) "本地记录读取失败" else "正在读取本地日历…", style = MaterialTheme.typography.bodySmall)
                        } else {
                            ReplayPracticeCalendar(days, pronunciationIds.orEmpty())
                            if (!current) Text("上次本地快照 · 正在更新", style = MaterialTheme.typography.labelSmall)
                        }
                        if (storeError || practiceReadError) TextButton(onClick = { if (storeError) onRetry() else refreshGeneration++ }) { Text("重试读取") }
                    }
                }
            }
            item(key = "details") {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("学习档案与工具", style = MaterialTheme.typography.titleMedium)
                        OutlinedButton(onClick = { assessmentOpen = true },
                            modifier = Modifier.fillMaxWidth().testTag("cefr_assessment_open")) {
                            Text("CEFR 能力测评（试用）")
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = onDetails) { Text("详细统计 / 同步") }
                            TextButton(onClick = onVideoStats) { Text("视频统计") }
                        }
                    }
                }
            }
            item(key = "management") {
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
        Column(Modifier.padding(horizontal = 10.dp, vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 2)
            Text(status, style = MaterialTheme.typography.labelSmall, maxLines = 1)
        }
    }
}

@Composable
internal fun DailyPracticeCard(
    progress: DailyPracticeProgress?, target: Int, storeError: Boolean,
    onTarget: (Int) -> Unit, onRetry: () -> Unit,
) {
    var goalOpen by remember { mutableStateOf(false) }
    val checkedIn = progress?.todayPracticeCount?.let { it > 0 } == true
    val goalMet = progress?.completed == true
    val palette = MaterialTheme.colorScheme
    Card(
        modifier = Modifier.fillMaxWidth().testTag("daily_practice_card"),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = palette.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("今日练习", style = MaterialTheme.typography.titleMedium)
                    Text(
                        when {
                            progress == null -> if (storeError) "本地记录暂不可读" else "正在读取学习记录"
                            goalMet -> "今日达标 · 已打卡"
                            checkedIn -> "今日已打卡 · 继续保持"
                            else -> "今天还没有有效练习"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (checkedIn) palette.primary else palette.onSurfaceVariant,
                    )
                }
                Box {
                    TextButton(onClick = { goalOpen = true }, modifier = Modifier.testTag("daily_goal_choice")) {
                        Text("目标 $target 项")
                    }
                    DropdownMenu(expanded = goalOpen, onDismissRequest = { goalOpen = false }) {
                        listOf(5, 10, 20, 30).forEach { count ->
                            DropdownMenuItem(text = { Text("每天 $count 项" + if (target == count) " · 已选" else "") },
                                onClick = { goalOpen = false; onTarget(count) })
                        }
                    }
                }
            }
            if (progress != null) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("${progress.todayPracticeCount} / $target",
                        modifier = Modifier.weight(1f).testTag("daily_practice_today"),
                        style = MaterialTheme.typography.headlineMedium, color = palette.primary)
                    Text("连续练习 ${progress.streakDays} 天",
                        modifier = Modifier.testTag("daily_practice_streak"),
                        style = MaterialTheme.typography.labelLarge)
                }
                LinearProgressIndicator(
                    progress = { (progress.todayPracticeCount.toFloat() / target).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val weekdays = listOf("一", "二", "三", "四", "五", "六", "日")
                    progress.last7Days.forEach { day ->
                        val active = day.count > 0
                        val today = day == progress.last7Days.lastOrNull()
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(if (today) "今" else weekdays[day.date.dayOfWeek.value - 1],
                                style = MaterialTheme.typography.labelSmall)
                            Surface(
                                modifier = Modifier.padding(top = 4.dp).size(28.dp),
                                shape = RoundedCornerShape(14.dp),
                                color = if (active) palette.primaryContainer else palette.surfaceVariant,
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(if (active) "✓" else "·",
                                        color = if (active) palette.onPrimaryContainer else palette.onSurfaceVariant,
                                        style = MaterialTheme.typography.titleSmall)
                                }
                            }
                        }
                    }
                }
                Text("实际练习一项即打卡；今日目标按练习项计，同一项目当天不重复累计。",
                    style = MaterialTheme.typography.labelSmall, color = palette.onSurfaceVariant)
            } else {
                if (storeError) TextButton(onClick = onRetry) { Text("重试读取") }
                else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }
    }
}
