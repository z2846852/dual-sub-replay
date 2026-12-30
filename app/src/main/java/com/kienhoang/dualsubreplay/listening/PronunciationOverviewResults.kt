package com.kienhoang.dualsubreplay.listening

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal data class OverviewLine(
    val id: String, val rows: List<PronunciationOverviewRow> = emptyList(), val title: String? = null,
)

internal fun overviewLines(rows: List<PronunciationOverviewRow>, layout: PronunciationOverviewLayout, columns: Int): List<OverviewLine> =
    when (layout) {
        PronunciationOverviewLayout.GROUP -> rows.groupBy { it.group }.flatMap { (title, group) ->
            listOf(OverviewLine("group_" + title, title = "$title · ${group.size}")) +
                group.map { OverviewLine(it.key.label, listOf(it)) }
        }
        PronunciationOverviewLayout.GRID -> buildList {
            val width = columns.coerceAtLeast(1)
            val cells = mutableListOf<PronunciationOverviewRow>()
            var used = 0
            fun flush() {
                if (cells.isNotEmpty()) add(OverviewLine(cells.first().key.label, cells.toList()))
                cells.clear()
                used = 0
            }
            for (row in rows) {
                val span = row.gridSpan(width)
                if (used + span > width) flush()
                cells.add(row)
                used += span
            }
            flush()
        }
        else -> rows.map { OverviewLine(it.key.label, listOf(it)) }
    }

private fun PronunciationOverviewRow.gridSpan(columns: Int) =
    if (key.expression) minOf(columns, 2) else 1

internal fun overviewGridColumns(width: Dp, fontScale: Float): Int =
    // Widen each card when accessibility text is enlarged. Keep long E previews to two lines.
    (width.value / (80f * fontScale.coerceAtLeast(1f))).toInt().coerceIn(1, 6)

/** Keep the stage visible independently of the score: "57 分" alone doesn't say what to do. */
@Composable
private fun OverviewStatus(row: PronunciationOverviewRow, modifier: Modifier = Modifier) {
    val stage = when (row.stage) {
        "pending" -> "待查评分"
        "recorded" -> "待上传"
        else -> pronunciationStageLabel(row.stage)
    }
    val score = row.score?.let { " · ${it}分" }.orEmpty()
    val latest = (if (row.retest) "复测 · " else "") + stage + score
    Text(latest, modifier, color = LocalContentColor.current, style = MaterialTheme.typography.labelSmall,
        maxLines = 2, overflow = TextOverflow.Ellipsis)
}

@Composable
internal fun OverviewTableHead() {
    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("编号", Modifier.width(46.dp), style = MaterialTheme.typography.labelSmall)
        Text("英文", Modifier.weight(1f), style = MaterialTheme.typography.labelSmall)
        Text("状态 / 分数", style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
internal fun OverviewResultLine(line: OverviewLine, layout: PronunciationOverviewLayout, columns: Int,
    anchor: PronunciationPromptKey?, enabled: Boolean, onSelect: (PronunciationPromptKey) -> Unit) {
    val c = MaterialTheme.colorScheme
    if (line.title != null) {
        Text(line.title, Modifier.padding(top = 10.dp, bottom = 3.dp),
            color = c.primary, style = MaterialTheme.typography.titleSmall)
        return
    }
    val isGrid = layout == PronunciationOverviewLayout.GRID
    val compact = layout == PronunciationOverviewLayout.TABLE
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        line.rows.forEach { row ->
            val current = row.key == anchor
            val base = when {
                row.score != null -> scoreColor(row.score)
                row.stage == "new" -> if (row.key.expression) Color(0xFFFFE6BA) else Color(0xFFD9EDFF)
                row.stage in setOf("green", "yellow", "red", "assisted") -> stageColor("heard")
                else -> stageColor(row.stage)
            }
            val fill = when {
                row.marks.isNotBlank() -> lerp(c.surface, base, .09f)
                isGrid -> base
                else -> lerp(c.surface, base, .22f)
            }
            val ink = scoreInk(fill)
            val span = if (isGrid) row.gridSpan(columns) else 1
            val cell = Modifier.weight(span.toFloat())
                .clickable(enabled, role = Role.Button) { onSelect(row.key) }
                .testTag("pronunciation_overview_" + row.key.label)
                .semantics { selected = current }
            val shape = RoundedCornerShape(if (compact) 4.dp else 12.dp)
            Surface(shape = shape, color = fill, contentColor = ink,
                border = if (current) BorderStroke(3.dp, ink) else null, modifier = cell) {
                val tap = Modifier.fillMaxWidth()
                if (isGrid) {
                    Column(tap.heightIn(min = 78.dp).padding(horizontal = 4.dp, vertical = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            Text(row.key.label, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
                            row.score?.let {
                                Surface(color = base, contentColor = scoreInk(base), shape = RoundedCornerShape(6.dp)) {
                                    Text("${it}分", Modifier.padding(horizontal = 3.dp), fontWeight = FontWeight.Bold,
                                        style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                        Text(markedSentence(row.text, row.marks, fill.luminance() > .45f), style = MaterialTheme.typography.bodySmall,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            fontWeight = FontWeight.SemiBold, maxLines = if (row.marks.isNotEmpty()) 6 else 2, overflow = TextOverflow.Ellipsis)
                        val state = when (row.stage) {
                            "pending" -> "待查评分"
                            "new" -> "未录"
                            else -> pronunciationStageLabel(row.stage)
                        }
                        Text(listOf(row.membership, row.recordedMode, if (row.retest) "复测" else "", state)
                            .filter { it.isNotBlank() }.joinToString(" · "), style = MaterialTheme.typography.labelSmall,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                } else {
                    Row(tap.heightIn(min = 48.dp).padding(horizontal = 8.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Surface(color = base, contentColor = scoreInk(base), shape = RoundedCornerShape(8.dp)) {
                            Text(row.key.label, Modifier.widthIn(min = 44.dp).padding(5.dp), style = MaterialTheme.typography.labelLarge,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center, fontWeight = FontWeight.Bold)
                        }
                        Column(Modifier.weight(1f)) {
                            Text(markedSentence(row.text, row.marks, fill.luminance() > .45f), style = if (compact) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
                                maxLines = if (compact) 1 else if (row.key.expression) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
                            val meta = listOf(row.membership, row.recordedMode, row.cause)
                                .filter { it.isNotBlank() }.joinToString(" · ")
                            if (meta.isNotBlank()) Text(meta, style = MaterialTheme.typography.labelSmall)
                        }
                        OverviewStatus(row, Modifier.widthIn(max = 110.dp))
                    }
                }
            }
        }
    }
}
