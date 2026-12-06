package com.kienhoang.dualsubreplay.listening

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private fun timeLabel(ms: Long): String = if (ms <= 0L) "尚无记录" else
    DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.of("Asia/Shanghai")).format(Instant.ofEpochMilli(ms))

@Composable
internal fun EnglishOverviewScreen(
    store: ListeningStore,
    state: ListeningSnapshot,
    syncStatus: String,
    connected: Boolean,
    busy: Boolean,
    onClose: () -> Unit,
    onRefresh: () -> Unit,
    onModule: (String) -> Unit,
    onAdaptive: (Int) -> Unit,
    adaptiveLoading: Boolean,
    onPractice: () -> Unit,
    onWeakness: (String, String?) -> Unit,
    onRetest: () -> Unit,
    onAudit: () -> Unit,
    onMaterial: (ListeningPack) -> Unit,
    onVocabulary: () -> Unit,
    homeMode: Boolean = false,
    immersionDays: List<com.kienhoang.dualsubreplay.data.ImmersionDay> = emptyList(),
    onOpenVideo: () -> Unit = {},
    onOpenVideoStats: () -> Unit = {},
    onOpenTranslate: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onRecallBrowse: () -> Unit = onPractice,
) {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("english_overview", android.content.Context.MODE_PRIVATE) }
    var goal by remember { mutableStateOf(prefs.getInt("daily_sentence_goal", 10).coerceIn(5, 50)) }
    var data by remember { mutableStateOf<EnglishOverviewData?>(null) }
    var practicalData by remember { mutableStateOf<PracticalSnapshot?>(null) }
    var period by remember { mutableStateOf(7) }
    var minutes by remember { mutableStateOf(prefs.getInt("adaptive_minutes",20).coerceIn(5,60)) }
    LaunchedEffect(state) {
        val result = withContext(Dispatchers.IO) { store.overview() to store.practicalSnapshot() }
        data = result.first
        practicalData = result.second
    }
    var dictionaryOpen by remember { mutableStateOf(false) }
    val calendarDays = remember(data, immersionDays) { data?.calendarDays.orEmpty().withVideoActivity(immersionDays) }
    val todayVideo = calendarDays.lastOrNull()
    val report = data
    val practical = practicalData
    Scaffold(topBar = {
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("English · 学习总览", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            TextButton(onClick = onRefresh, enabled = !busy) { Text(if (busy) "同步中" else if (connected) "同步" else "连接") }
            if (homeMode) TextButton(onClick = onOpenSettings, modifier = Modifier.testTag("home_settings")) { Text("设置") }
            else TextButton(onClick = onClose, modifier = Modifier.testTag("english_overview_close")) { Text("关闭") }
        }
    }) { inset ->
        if (report == null || practical == null) {
            Column(Modifier.fillMaxSize().padding(inset).padding(16.dp)) { Text("正在整理本地学习数据…") }
        } else LazyColumn(
            modifier = Modifier.fillMaxSize().padding(inset).padding(horizontal = 12.dp).testTag("english_overview"),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    ModuleTile("词汇", "360 · 词典", (calendarDays.lastOrNull()?.vocabularyIds?.size ?: 0).toString() + " 今日", Modifier.weight(1f).testTag("dictionary_goals_open")) { dictionaryOpen = true }
                    ModuleTile("听力复述", "台词 · 听辨", report.days.last().practicedIds.size.toString() + " 句", Modifier.weight(1f).testTag("home_recall")) { onRecallBrowse() }
                    ModuleTile("复习", "错题 · 到期", (report.dueWeakness + report.dueRetests).toString() + " 待练", Modifier.weight(1f).testTag("home_review")) { onWeakness("全部", null) }
                    ModuleTile("Replay", "视频 · 字幕", videoStudyTime(todayVideo?.videoMs ?: 0L), Modifier.weight(1f).testTag("home_video")) { onOpenVideo() }
                }
            }
            item {
                OverviewCard("学习日历") {
                    ReplayPracticeCalendar(calendarDays)
                }
            }
            item {
                OverviewCard("选择学习内容") {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Button(onClick = { dictionaryOpen = true }, modifier = Modifier.weight(1f)) { Text("词表 · 英英学习") }
                        OutlinedButton(onClick = onRecallBrowse, modifier = Modifier.weight(1f)) { Text("听力 · 剧情台词") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = onVocabulary) { Text("生词复习") }
                        TextButton(onClick = onRetest) { Text("隔天复查") }
                        TextButton(onClick = { onWeakness("到期", null) }) { Text("弱点复习") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { onModule("vocabulary") }) { Text("实用词组") }
                        TextButton(onClick = { onModule("listening") }) { Text("听懂意思") }
                        TextButton(onClick = { onModule("reading") }) { Text("阅读") }
                        TextButton(onClick = { onModule("speaking") }) { Text("口语") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = onOpenTranslate) { Text("中英互译") }
                        TextButton(onClick = onOpenVideoStats) { Text("视频时长统计") }
                    }
                    Text("听力复述以准确复现声音对应的台词为目标，不强制先理解意思。", style = MaterialTheme.typography.bodySmall)
                }
            }
            item { BraveMilestoneCard() }
            item {
                OverviewCard("今日训练 · " + report.today) {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text("连续训练 · 预计 "+minutes+" 分钟",modifier=Modifier.weight(1f))
                        TextButton(enabled=minutes>5,onClick={minutes-=5;prefs.edit().putInt("adaptive_minutes",minutes).apply()}) { Text("−") }
                        TextButton(enabled=minutes<60,onClick={minutes+=5;prefs.edit().putInt("adaptive_minutes",minutes).apply()}) { Text("+") }
                    }
                    Button(enabled=!adaptiveLoading,onClick={onAdaptive(minutes)},modifier=Modifier.fillMaxWidth().testTag("start_adaptive")) {
                        Text(if(adaptiveLoading) "正在整理题目…" else "开始今日连续训练")
                    }
                    Text("优先到期词汇和有实际证据的弱点，随时跳过；最后可自由口语。",style=MaterialTheme.typography.labelSmall)
                    val today = report.days.last()
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("句子目标", style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                        TextButton(enabled = goal > 5, onClick = { goal -= 5; prefs.edit().putInt("daily_sentence_goal", goal).apply() }) { Text("−") }
                        Text(goal.toString())
                        TextButton(enabled = goal < 50, onClick = { goal += 5; prefs.edit().putInt("daily_sentence_goal", goal).apply() }) { Text("+") }
                    }
                    PlanRow("词汇", today.vocabularyIds.size, 10, "练习", { dictionaryOpen = true })
                    PlanRow("听力复述", today.practicedIds.size, goal, "练习", onPractice)
                    PlanRow("弱点复习", report.doneWeakness, report.doneWeakness + report.dueWeakness,
                        "复习", { onWeakness("到期", null) }, report.dueWeakness > 0)
                    PlanRow("隔天复查", report.doneRetests, report.doneRetests + report.dueRetests,
                        "复查", onRetest, report.dueRetests > 0)
                    PlanRow("阅读理解", practical.todayReviews["reading"] ?: 0, 1, "阅读", { onModule("reading") })
                    PlanRow("自由口语", practical.todayRaw, 1, "表达", { onModule("speaking") })
                    Text("今日独立首次正确 " + (today.accuracy?.let { it.toString() + "%" } ?: "暂无") +
                        " · 样本 " + today.independentChecks + " · Raw " + today.rawCount,
                        style = MaterialTheme.typography.bodySmall)
                    Text("复习目标随到期队列更新；已练不等于已掌握，重新到期可再次练习。", style = MaterialTheme.typography.labelSmall)
                }
            }
            item {
                OverviewCard("English 仓库") {
                    Text(if (connected) "已配置 GitHub 连接" else "未连接 · 可离线使用本地数据",
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    Text("课程同步 " + timeLabel(report.lastContentSync) + "  ·  历史读取 " + timeLabel(report.lastHistorySync),
                        style = MaterialTheme.typography.bodySmall)
                    if (syncStatus.isNotBlank()) Text(syncStatus, style = MaterialTheme.typography.bodySmall)
                    MetricRow("仓库课程" to (if (report.manifestPacks < 0) "未记录" else report.manifestPacks.toString()),
                        "课程句数" to (if (report.manifestLines < 0) "未记录" else report.manifestLines.toString()),
                        "本地缓存" to report.cachedPacks.toString())
                    MetricRow("本地已同步" to report.syncedRecords.toString(), "待上传" to report.pendingUploads.toString(),
                        "待删除" to report.pendingDeletes.toString())
                    Text("上次读取云端历史 " + (if (report.historyFetchCount < 0) "未记录" else report.historyFetchCount.toString() + " 条") +
                        " · 本地缓存 " + report.cachedLines + " 句",
                        style = MaterialTheme.typography.labelSmall)
                    Text("显示已同步快照和本地记录，不是 GitHub 实时完整计数。", style = MaterialTheme.typography.labelSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Button(onClick = onRefresh, enabled = !busy, modifier = Modifier.weight(1f)) { Text(if (connected) "拉取最新数据" else "配置连接") }
                        OutlinedButton(onClick = onAudit, modifier = Modifier.weight(1f)) { Text("审核上传") }
                    }
                }
            }
            item {
                OverviewCard("个人弱点") {
                    MetricRow("已观察" to report.observedWeaknesses.toString(), "待验证" to report.candidates.toString(), "到期" to report.dueWeakness.toString())
                    report.topWeaknesses.forEach { weak ->
                        Row(Modifier.fillMaxWidth().clickable { onWeakness("全部", weak.key.id) }.padding(vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(weak.key.expected.ifBlank { "（无）" } + " → " + weak.key.observed.ifBlank { "（漏词）" },
                                    style = MaterialTheme.typography.bodyMedium)
                                Text(weak.key.label, style = MaterialTheme.typography.labelSmall)
                            }
                            Text(weak.evidence.size.toString() + " 条证据")
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { onWeakness("全部", null) }, modifier = Modifier.weight(1f)) { Text("全部弱点") }
                        TextButton(onClick = { onWeakness("候选", null) }, modifier = Modifier.weight(1f)) { Text("待验证") }
                        TextButton(onClick = { onModule("speaking") }, modifier = Modifier.weight(1f)) { Text("Raw " + report.rawNotes) }
                    }
                }
            }
            item {
                OverviewCard("学习趋势") {
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        listOf(7,14,30).forEach { n ->
                            FilterChip(selected = period == n, onClick = { period = n }, label = { Text(n.toString() + "天") })
                        }
                    }
                    val days = report.days.takeLast(period)
                    val checks = days.sumOf { it.independentChecks }
                    val correct = days.sumOf { it.independentPasses }
                    MetricRow("练习句日数" to days.sumOf { it.practicedIds.size }.toString(),
                        "独立正确率" to (if (checks == 0) "暂无" else (correct * 100 / checks).toString() + "%"),
                        "独立样本" to checks.toString())
                    val causes=when(period) { 14->report.cause14;30->report.cause30;else->report.cause7 }
                    Text("错因分布 · "+causes.attempts+" 次未通过",style=MaterialTheme.typography.titleSmall)
                    RecallCauses.labels.forEach { (key,label) ->
                        val n=causes.counts[key] ?: 0
                        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                            Text(label,modifier=Modifier.weight(1f),style=MaterialTheme.typography.labelSmall)
                            LinearProgressIndicator(progress={n.toFloat()/causes.attempts.coerceAtLeast(1)},modifier=Modifier.weight(1f))
                            Text(n.toString(),style=MaterialTheme.typography.labelSmall)
                        }
                    }
                    Text("未标注 "+causes.unmarked+" 次；多选原因可能重叠，不推断未知原因。",style=MaterialTheme.typography.labelSmall)
                    Text("练习句数 / 日（同日同句去重）", style = MaterialTheme.typography.labelMedium)
                    TrendBars(days.map { it.practicedIds.size }, days.map { it.date }, fixedMax = null)
                    Text("首次无提示正确率 / 日（空白 = 无样本）", style = MaterialTheme.typography.labelMedium)
                    TrendBars(days.map { it.accuracy }, days.map { it.date }, fixedMax = 100)
                    Text("区间正确率按样本加权；不将重复核对、提示后通过计为首次独立通过。", style = MaterialTheme.typography.labelSmall)
                    val activity = practical.days.takeLast(period)
                    Text("词汇练习 / 日（自评）", style = MaterialTheme.typography.labelMedium)
                    TrendBars(activity.map { it.words },activity.map { it.date },fixedMax = null)
                    Text("听懂意思练习 / 日",style = MaterialTheme.typography.labelMedium)
                    TrendBars(activity.map { it.listening },activity.map { it.date },fixedMax = null)
                    Text("阅读练习 / 日",style = MaterialTheme.typography.labelMedium)
                    TrendBars(activity.map { it.reading },activity.map { it.date },fixedMax = null)
                    Text("口语 Raw / 日（篇数，不代表流利度）",style = MaterialTheme.typography.labelMedium)
                    TrendBars(activity.map { it.raw },activity.map { it.date },fixedMax = null)
                }
            }
            item {
                OverviewCard("专项教材 · " + report.materials.size + " 本") {
                    if (report.materials.isEmpty()) Text("暂无教材，点击同步读取 English manifest。")
                    report.materials.forEach { material ->
                        Column(Modifier.fillMaxWidth().clickable { onMaterial(material.pack) }.padding(vertical = 5.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(material.pack.title, style = MaterialTheme.typography.titleSmall)
                            Text(materialKindLabel(material.pack.kind) + " · " + material.passed + "/" + material.pack.lines.size + " 句已通过",
                                style = MaterialTheme.typography.labelSmall)
                            LinearProgressIndicator(progress = { material.passed.toFloat() / material.pack.lines.size.coerceAtLeast(1) },
                                modifier = Modifier.fillMaxWidth())
                        }
                    }
                    TextButton(onClick = { onWeakness("教材", null) }) { Text("全部个人教材") }
                }
            }
            item {
                OverviewCard("原有生词与听辨复习") {
                    MetricRow("已收藏" to report.savedVocabulary.toString(), "到期词卡" to report.dueVocabulary.toString())
                    TextButton(onClick = onVocabulary) { Text("进入听力词汇复习") }
                }
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
    }
    if (dictionaryOpen) DictionaryWorkspaceDialog(store, state.recallRevision) { dictionaryOpen = false }
}

@Composable
private fun ModuleTile(title: String, subtitle: String, status: String, modifier: Modifier, onClick: () -> Unit) {
    Card(modifier = modifier.clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
        Column(Modifier.padding(7.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1)
            Text(subtitle, style = MaterialTheme.typography.labelSmall, maxLines = 1)
            Text(status, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun OverviewCard(title: String, content: @Composable () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
private fun MetricRow(vararg values: Pair<String, String>) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        values.forEach { (label, value) ->
            Column(Modifier.weight(1f).background(MaterialTheme.colorScheme.surface, RoundedCornerShape(8.dp)).padding(8.dp)) {
                Text(value, style = MaterialTheme.typography.titleLarge)
                Text(label, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
private fun PlanRow(label: String, done: Int, total: Int, action: String, onClick: () -> Unit, enabled: Boolean = true) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row {
                Text(label, modifier = Modifier.weight(1f))
                Text(if (total == 0) "无到期" else "$done/$total", style = MaterialTheme.typography.labelMedium)
            }
            LinearProgressIndicator(progress = { if (total == 0) 1f else (done.toFloat()/total).coerceIn(0f,1f) }, modifier = Modifier.fillMaxWidth())
        }
        TextButton(onClick = onClick, enabled = enabled) { Text(action) }
    }
}

@Composable
private fun TrendBars(values: List<Int?>, dates: List<String>, fixedMax: Int?) {
    val color = MaterialTheme.colorScheme.primary
    val grid = MaterialTheme.colorScheme.outlineVariant
    val max = fixedMax ?: (values.filterNotNull().maxOrNull() ?: 1).coerceAtLeast(1)
    Canvas(Modifier.fillMaxWidth().height(86.dp)) {
        val spacing = size.width / values.size.coerceAtLeast(1)
        for (i in 0..2) {
            val y = size.height * i / 2f
            drawLine(grid, Offset(0f,y), Offset(size.width,y), strokeWidth = 1f)
        }
        values.forEachIndexed { index, v ->
            if (v != null) {
                val x = (index + 0.5f)*spacing
                val h = (size.height * v.toFloat()/max).coerceIn(0f,size.height)
                drawLine(color, Offset(x,size.height), Offset(x,size.height-h.coerceAtLeast(2f)),
                    strokeWidth = (spacing*0.56f).coerceAtLeast(1f), cap = StrokeCap.Butt)
            }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(dates.firstOrNull()?.takeLast(5).orEmpty(), style = MaterialTheme.typography.labelSmall)
        Text("最大 " + max + if (fixedMax != null) "%" else "", style = MaterialTheme.typography.labelSmall)
        Text(dates.lastOrNull()?.takeLast(5).orEmpty(), style = MaterialTheme.typography.labelSmall)
    }
}
