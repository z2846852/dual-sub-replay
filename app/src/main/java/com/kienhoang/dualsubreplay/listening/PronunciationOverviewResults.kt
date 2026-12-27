package com.kienhoang.dualsubreplay.listening

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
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
        PronunciationOverviewLayout.GRID -> rows.chunked(columns.coerceAtLeast(1)).map { OverviewLine(it.first().key.label, it) }
        else -> rows.map { OverviewLine(it.key.label, listOf(it)) }
    }

internal fun overviewGridColumns(width: Dp, fontScale: Float): Int =
    // Widen each card when accessibility text is enlarged. Keep long E previews to two lines.
    (width.value / (106f * fontScale.coerceAtLeast(1f))).toInt().coerceIn(1, 6)

/** Keep the stage visible independently of the score: "57 分" alone doesn't say what to do. */
@Composable
private fun OverviewStatus(row: PronunciationOverviewRow, modifier: Modifier = Modifier) {
    val c = MaterialTheme.colorScheme
    val tint = when (row.stage) {
        "red" -> c.error
        "yellow", "review" -> c.tertiary
        "pending", "recorded" -> c.primary
        else -> c.onSurfaceVariant
    }
    val stage = when (row.stage) {
        "pending" -> "待查评分"
        "recorded" -> "待上传"
        else -> pronunciationStageLabel(row.stage)
    }
    val score = row.score?.let { " · ${it}分" }.orEmpty()
    val latest = (if (row.retest) "复测 · " else "") + stage + score
    Text(latest, modifier, color = tint, style = MaterialTheme.typography.labelSmall,
        maxLines = 1, overflow = TextOverflow.Ellipsis)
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
            val cell = Modifier.weight(1f)
                .testTag("pronunciation_overview_" + row.key.label)
                .semantics { selected = current }
                .clickable(enabled, role = Role.Button) { onSelect(row.key) }
            Surface(shape = RoundedCornerShape(if (compact) 2.dp else 10.dp),
                color = if (current) c.secondaryContainer else c.surfaceContainerLow, modifier = cell) {
                if (isGrid) {
                    val density = LocalDensity.current
                    val bodyLine = with(density) { MaterialTheme.typography.bodySmall.lineHeight.toDp() }
                    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(row.key.label + row.membership.takeIf(String::isNotBlank)?.let { " · $it" }.orEmpty(),
                            color = if (current) c.onSecondaryContainer else c.onSurfaceVariant,
                            style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(row.text, Modifier.heightIn(min = bodyLine * 2), style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        OverviewStatus(row)
                    }
                } else {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(row.key.label, Modifier.width(46.dp), style = MaterialTheme.typography.labelLarge,
                            color = if (current) c.onSecondaryContainer else c.onSurfaceVariant)
                        Column(Modifier.weight(1f)) {
                            Text(row.text, style = if (compact) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
                                maxLines = if (compact) 1 else 2, overflow = TextOverflow.Ellipsis)
                            if (row.membership.isNotBlank()) Text(row.membership, color = c.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                        }
                        OverviewStatus(row)
                    }
                }
            }
        }
        if (isGrid) repeat(columns - line.rows.size) { Spacer(Modifier.weight(1f)) }
    }
}
