package com.kienhoang.dualsubreplay.listening

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import com.kienhoang.dualsubreplay.data.EnglishIpa
import java.time.ZoneId
import org.json.JSONObject

@Composable
internal fun PronunciationDashboard(
    active: List<JSONObject>, submitted: List<Pair<JSONObject, JSONObject>>, enabled: Boolean,
    recent: (Int) -> Boolean, train: (List<Int>) -> Unit, inspect: (JSONObject, JSONObject) -> Unit,
) {
    val revision by EnglishIpa.revision.collectAsState()
    val samples = remember(submitted) { submitted.mapNotNull { (word, a) -> word.voiceSample(a) } }
    val plan = trainingSet(active, System.currentTimeMillis(), recent)
    val edges = remember(active, revision) {
        active.mapNotNull { it.currentWeakness() }.flatMap { row ->
            voiceEdges(row, pronunciationIpaVariants(EnglishIpa.of(row.word.wordText()))).map { it to row }
        }.groupBy({ it.first }, { it.second }).entries.sortedByDescending { it.value.size }
    }
    var focus by remember { mutableStateOf("") }
    val group = edges.firstOrNull { it.key == focus } ?: edges.firstOrNull()
    val rows = group?.value.orEmpty()
    var selected by remember(group?.key) { mutableIntStateOf(-1) }
    val point = rows.firstOrNull { it.word.wordId() == selected } ?: rows.firstOrNull()
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("今日独立练习", style = MaterialTheme.typography.titleMedium)
                Text("优先练 3 天前的错词和跟读词，再用新词补足。近期听过示范的词暂缓。", style = MaterialTheme.typography.bodySmall)
                if (plan.isEmpty()) Text("暂时没有适合独立复测的词。回总览可以继续练未录的词。")
                else Button(onClick = { train(plan) }, enabled = enabled) { Text("开始 " + plan.size + " 词 · 约 5 分钟") }
            }
        }
        Text("发音偏差图谱", style = MaterialTheme.typography.titleMedium)
        if (point == null) Text("还没有根据录音确认的发音偏差。在总览上传录音；评分出来后，点「拉取评分」即可在这里查看。")
        else {
            Text("标准音 → 听感 · 按词去重，点选查看关联词", style = MaterialTheme.typography.bodySmall)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                edges.forEach { entry ->
                    FilterChip(selected = entry.key == group?.key, onClick = { focus = entry.key },
                        label = { Text(entry.key + " · " + entry.value.size) })
                }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                rows.forEach { row ->
                    FilterChip(selected = row == point, onClick = { selected = row.word.wordId() },
                        label = { Text(row.word.wordText()) })
                }
            }
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text(point.word.wordText() + (if (point.assisted) " · 跟读" else " · 独立") +
                        (point.score?.let { "  $it 分" } ?: ""), style = MaterialTheme.typography.titleMedium)
                    Text(pronunciationFeedback(point.result), style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = { inspect(point.word, point.attempt) }, enabled = enabled) { Text("听原录音与标准音") }
                }
            }
            val practice = rows.map { it.word }.filter { it.needsIndependentPractice() && !recent(it.wordId()) }.map { it.wordId() }
            OutlinedButton(enabled = enabled && practice.isNotEmpty(), onClick = { train(practice) }) {
                Text(if (practice.isEmpty()) "这组正在等分析或刚听过示范" else "重练这组 · " + practice.size + " 词")
            }
        }
        VoiceChart(samples)
        HorizontalDivider()
    }
}

@Composable
private fun VoiceChart(samples: List<VoiceSample>) {
    val days = remember(samples) { voiceTrend(samples, ZoneId.systemDefault()).entries.toList().takeLast(7) }
    Text("最近 7 个有评分的练习日", style = MaterialTheme.typography.titleMedium)
    if (days.isEmpty()) {
        Text("尚无可核实的数字评分，未评分记录不计为零分。")
        return
    }
    val colors = MaterialTheme.colorScheme
    for (assisted in listOf(false, true)) {
        val ink = if (assisted) colors.tertiary else colors.primary
        val groups = days.map { day -> day.value.filter { it.assisted == assisted }.mapNotNull { it.score } }
        val scores = groups.flatten()
        Text((if (assisted) "跟读" else "独立") + if (scores.isEmpty()) " · 暂无评分" else
            " · 均分 " + kotlin.math.round(scores.average()).toInt() + " · " + scores.size + " 次",
            color = ink, style = MaterialTheme.typography.titleSmall)
        if (scores.isEmpty()) continue
        Canvas(Modifier.fillMaxWidth().height(64.dp)) {
            val dx = size.width / groups.size
            val pad = 5.dp.toPx()
            for (level in 0..2) {
                val y = pad + (size.height - 2 * pad) * level / 2
                drawLine(colors.outlineVariant, Offset(0f,y), Offset(size.width,y))
            }
            var last: Offset? = null
            groups.forEachIndexed { i, values ->
                if (values.isEmpty()) last = null else {
                    val p = Offset(dx * (i + .5f), pad + (size.height - 2 * pad) * (1f - values.average().toFloat() / 100))
                    last?.let { drawLine(ink, it, p, 2.dp.toPx()) }
                    drawCircle(ink, 4.dp.toPx(), p)
                    last = p
                }
            }
        }
        Row(Modifier.fillMaxWidth()) {
            days.forEachIndexed { i, day ->
                val label = groups[i].takeIf { it.isNotEmpty() }?.let { kotlin.math.round(it.average()).toInt().toString() } ?: "—"
                Text("${day.key.monthValue}/${day.key.dayOfMonth}\n$label", Modifier.weight(1f),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
    Text("按录音日期统计日均分，含复测。缺测留空，词目难度可能不同。", style = MaterialTheme.typography.bodySmall)
}
