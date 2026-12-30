package com.kienhoang.dualsubreplay.listening

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun stageColor(stage: String): Color = when (stage) {
    "green" -> Color(0xFF79DDA4)
    "yellow" -> Color(0xFFFFD461)
    "red" -> Color(0xFFFF8987)
    "assisted" -> Color(0xFF66D9D1)
    "heard" -> Color(0xFF80BFFF)
    "impression" -> Color(0xFFEBCD9A)
    "review" -> Color(0xFFFFAE77)
    "uncertain" -> Color(0xFFDCB7A1)
    "pending" -> Color(0xFFC6A5FF)
    "recorded" -> Color(0xFFEDA5D7)
    "local" -> Color(0xFFB8BFD4)
    else -> MaterialTheme.colorScheme.surfaceVariant
}

private val ink = Color(0xFF102135)

internal fun scoreColor(score: Int): Color =
    Color.hsl(score.coerceIn(0, 100) * 1.2f, 1f, .5f)

internal fun scoreInk(color: Color): Color =
    if (color.luminance() > .179f) Color.Black else Color.White

@Composable
internal fun PronunciationCell(
    id: Int, stage: String, current: Boolean, label: String, enabled: Boolean, score: Int? = null,
    word: String = "", onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(10.dp)
    val unrecorded = stage == "new"
    val fill = score?.let(::scoreColor) ?: if (stage in setOf("green", "yellow", "red", "assisted")) stageColor("heard") else stageColor(stage)
    val foreground = if (score != null) scoreInk(fill) else if (unrecorded) colors.onSurfaceVariant else ink
    val outline = if (colors.background.luminance() < .5f) Color.White else Color(0xFF102135)
    Box(
        Modifier.height(if (word.isBlank()) 48.dp else 60.dp).clip(shape)
            .background(fill)
            .then(if (current) Modifier.border(3.dp, outline, shape) else Modifier)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label + (score?.let { " $it 分" } ?: ""); selected = current },
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(id.toString(), color = foreground, style = MaterialTheme.typography.labelLarge,
                fontWeight = if (current) FontWeight.Bold else FontWeight.Medium, maxLines = 1)
            if (word.isNotBlank()) Text(word, color = foreground, style = MaterialTheme.typography.labelSmall,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 3.dp))
            if (score != null) Text("$score", color = foreground, style = MaterialTheme.typography.labelSmall)
        }
        if (current && score == null && word.isBlank()) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp)
            .size(12.dp, 3.dp).background(foreground, CircleShape))
    }
}

@Composable
internal fun PronunciationBadge(stage: String, score: Int? = null) {
    val fill = score?.let(::scoreColor) ?: if (stage in setOf("green", "yellow", "red", "assisted")) stageColor("heard") else stageColor(stage)
    Text(score?.let { "$it 分" } ?: pronunciationStageLabel(stage), color = if (score != null) scoreInk(fill) else if (stage == "new") MaterialTheme.colorScheme.onSurfaceVariant else ink,
        style = MaterialTheme.typography.labelMedium, modifier = Modifier.background(fill, CircleShape)
            .padding(horizontal = 8.dp, vertical = 3.dp))
}

@Composable
internal fun PronunciationHeading(id: Int, word: String, stage: String, enabled: Boolean, score: Int? = null, onHistory: () -> Unit) {
    val title = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold)
    val label = MaterialTheme.typography.labelLarge
    val badge = MaterialTheme.typography.labelMedium
    val measure = rememberTextMeasurer()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Measure the actual typeface: long words get the whole line rather than breaking
        // between a badge and the history button. The budget covers gaps, padding and button.
        val separate = measure.measure(word, title).size.width + measure.measure("#" + id, label).size.width +
            measure.measure(score?.let { "$it 分" } ?: pronunciationStageLabel(stage), badge).size.width +
            with(androidx.compose.ui.platform.LocalDensity.current) { 102.dp.roundToPx() } > constraints.maxWidth
        Column {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("#" + id, color = MaterialTheme.colorScheme.onSurfaceVariant, style = label)
                if (separate) Spacer(Modifier.weight(1f)) else Text(word, Modifier.weight(1f), style = title)
                PronunciationBadge(stage, score)
                TextButton(enabled = enabled, onClick = onHistory, contentPadding = PaddingValues(0.dp)) { Text("历史") }
            }
            if (separate) Text(word, style = title, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun LegendEntry(stage: String, count: Int) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.size(10.dp).background(stageColor(stage), CircleShape)
            .then(if (stage == "new") Modifier.border(1.dp, MaterialTheme.colorScheme.outline, CircleShape) else Modifier))
        Text(pronunciationStageLabel(stage) + " " + count,
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PronunciationLegend(counts: Map<String, Int>, modifier: Modifier = Modifier, current: String? = null) {
    Box(modifier.padding(end = 4.dp), contentAlignment = Alignment.CenterStart) {
        if (counts.size <= 2) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for ((stage, count) in counts) LegendEntry(stage, count)
            }
        } else {
            val stage = current?.takeIf { it in counts } ?: counts.keys.first()
            var expanded by remember { mutableStateOf(false) }
            Row(Modifier.heightIn(min = 44.dp).clickable(role = Role.Button, onClickLabel = "查看全部颜色") { expanded = true },
                verticalAlignment = Alignment.CenterVertically) {
                LegendEntry(stage, counts.getValue(stage))
                Icon(Icons.Filled.ArrowDropDown, "全部颜色", tint = MaterialTheme.colorScheme.primary)
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                for ((key, n) in counts) Box(Modifier.padding(horizontal = 14.dp, vertical = 7.dp)) { LegendEntry(key, n) }
            }
        }
    }
}

/** Keep the grid accessible and make scrollable content discoverable on a short screen. */
@Composable
internal fun Modifier.practiceCardScroll(): Modifier {
    val scroll = rememberScrollState()
    val thumb = MaterialTheme.colorScheme.primary.copy(alpha = .7f)
    return drawWithContent {
        drawContent()
        val range = scroll.maxValue
        val inset = 14.dp.toPx()
        val track = size.height - 2 * inset
        if (range > 0 && range != Int.MAX_VALUE && track > 0f) {
            val height = (track * size.height / (size.height + range)).coerceIn(minOf(20.dp.toPx(), track), track)
            val y = inset + (track - height) * scroll.value / range
            val x = size.width - 4.dp.toPx()
            drawLine(thumb, Offset(x, y), Offset(x, y + height), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
        }
    }.verticalScroll(scroll)
}

@Composable
internal fun PronunciationFeedback(text: String, compact: Boolean = false, expandable: Boolean = true) {
    if (text.isBlank()) return
    if (!expandable) {
        Text(text, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            style = if (compact) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface)
        return
    }
    var expanded by remember(text) { mutableStateOf(false) }
    var canExpand by remember(text) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clickable(enabled = expanded || canExpand, role = Role.Button,
        onClickLabel = if (expanded) "收起听辨" else "展开听辨") { expanded = !expanded }.padding(vertical = 4.dp)) {
        Text(text, style = if (compact) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = if (expanded) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (!expanded) canExpand = it.hasVisualOverflow })
        if (expanded || canExpand) Text(if (expanded) "收起" else "展开全文", style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
internal fun PronunciationInput(
    value: String, onValueChange: (String) -> Unit, enabled: Boolean, recording: Boolean, levels: List<Float>,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(10.dp)
    var focused by remember { mutableStateOf(false) }
    val style = MaterialTheme.typography.bodyMedium
    val container = Modifier.fillMaxWidth().heightIn(min = 46.dp).background(colors.surface, shape)
        .border(1.dp, if (focused || recording) colors.primary else colors.outlineVariant, shape)
    if (recording) {
        Row(container.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("录音中", style = MaterialTheme.typography.labelMedium, color = colors.primary)
            Canvas(Modifier.weight(1f).height(36.dp).semantics { contentDescription = "实时录音音量" }) {
                val step = size.width / levels.size
                levels.forEachIndexed { i, level ->
                    val h = (level * size.height * .45f).coerceAtLeast(1f)
                    val x = (i + .5f) * step
                    drawLine(colors.primary, Offset(x, size.height / 2 - h), Offset(x, size.height / 2 + h),
                        strokeWidth = step * .52f, cap = StrokeCap.Round)
                }
            }
        }
    } else {
        BasicTextField(value = value, onValueChange = onValueChange, enabled = enabled, singleLine = true,
            textStyle = style.copy(color = colors.onSurface), cursorBrush = SolidColor(colors.primary),
            modifier = container.onFocusChanged { focused = it.isFocused }.semantics { contentDescription = "输入法文字（可选）" },
            decorationBox = { inner ->
                Box(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) Text("输入法文字（可选）", color = colors.onSurfaceVariant, style = style)
                    inner()
                }
            })
    }
}
