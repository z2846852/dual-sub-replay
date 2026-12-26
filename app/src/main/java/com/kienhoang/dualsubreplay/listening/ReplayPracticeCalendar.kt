package com.kienhoang.dualsubreplay.listening

import android.app.DatePickerDialog
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.z2846852.mykit.FourQuadrantCalendar
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId

private val calendarLabels = listOf("词汇", "听力复述", "复习与发音", "视频分钟")
private val calendarColors = listOf("#65d9a8", "#68c9fc", "#f2c775", "#bb9aef")

@Composable
internal fun ReplayPracticeCalendar(
    days: List<OverviewDay>, pronunciationIds: Map<LocalDate, Set<String>> = emptyMap(),
) {
    if (days.isEmpty()) {
        Text("暂无练习记录", style = MaterialTheme.typography.bodySmall)
        return
    }
    val context = LocalContext.current
    val byDate = remember(days) { days.associateBy { it.date } }
    val categories = remember {
        JSONArray(calendarLabels.indices.map { i ->
            JSONObject().put("label", calendarLabels[i]).put("color", calendarColors[i])
        })
    }
    fun pronunciationCount(row: OverviewDay): Int =
        pronunciationIds[LocalDate.parse(row.date)]?.size ?: 0
    fun counts(row: OverviewDay): List<Int> = row.calendarCounts().mapIndexed { i, count ->
        if (i == 2) count + pronunciationCount(row) else count
    }
    val calendarData = remember(days, pronunciationIds) {
        JSONArray(days.map { row ->
            JSONObject().put("day", row.date).put("counts", JSONArray(counts(row)))
        })
    }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var jumpCount by remember { mutableStateOf(0) }
    val visibleDay = selected?.let(byDate::get) ?: days.last()
    val activeDate = visibleDay.date
    AndroidView(
        factory = { FourQuadrantCalendar(it) },
        modifier = Modifier.fillMaxWidth().height(252.dp).testTag("replay_practice_calendar"),
        onReset = null,
        onRelease = { view ->
            view.onDaySelected = null
            view.onRangeSelected = null
            view.onCategorySelected = null
            view.destroy()
        },
        update = { view ->
            view.onDaySelected = { day -> if (day in byDate) selected = day }
            val key = calendarData to jumpCount
            if (view.tag != key) {
                view.tag = key
                view.setCalendar("最近 366 天", categories, calendarData, intArrayOf(2, 5, 10),
                    selected = activeDate, focusLatest = selected == null,
                    options = JSONObject().put("start", days.first().date).put("end", days.last().date)
                        .put("help", "绿：词汇条目；蓝：复述句数；橙：复习、专项和实际发音项；紫：英语视频分钟。颜色越深，记录越多。左右滑动，点日期看详情。"))
            } else view.selectDay(activeDate)
        },
    )
    Text("词汇、复述与复习按北京时间；视频沿用设备当地日期。只统计真实记录，不会触发同步。", style = MaterialTheme.typography.labelSmall)
    Column(verticalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.testTag("replay_practice_calendar_details")) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = {
                val day = LocalDate.parse(activeDate)
                val zone = ZoneId.systemDefault()
                DatePickerDialog(context, { _, year, month, date ->
                    val picked = LocalDate.of(year, month + 1, date).toString()
                    if (picked in byDate) selected = picked
                }, day.year, day.monthValue - 1, day.dayOfMonth).apply {
                    datePicker.minDate = LocalDate.parse(days.first().date).atStartOfDay(zone).toInstant().toEpochMilli()
                    datePicker.maxDate = LocalDate.parse(days.last().date).atStartOfDay(zone).toInstant().toEpochMilli()
                }.show()
            }, modifier = Modifier.testTag("replay_practice_choose_date")) { Text("选择日期 · $activeDate") }
            if (activeDate != days.last().date) TextButton(onClick = { selected = null; jumpCount++ }) { Text("看今天") }
        }
        val tally = counts(visibleDay)
        if (tally.sum() == 0) Text("当天没有这四类练习记录", style = MaterialTheme.typography.bodySmall)
        else Text(calendarLabels.indices.joinToString("  ·  ") { i -> calendarLabels[i] + " " + tally[i] },
            style = MaterialTheme.typography.bodySmall)
        if (pronunciationCount(visibleDay) > 0) Text("当天发音练习 ${pronunciationCount(visibleDay)} 项（按题去重）",
            style = MaterialTheme.typography.labelSmall)
        if (visibleDay.videoMs > 0) Text("英语视频实际观看 " + videoStudyTime(visibleDay.videoMs), style = MaterialTheme.typography.labelSmall)
        visibleDay.accuracy?.let { rate ->
            Text("独立首次正确率 ${rate}% · ${visibleDay.independentChecks} 个样本", style = MaterialTheme.typography.labelSmall)
        }
    }
}
