package com.kienhoang.dualsubreplay.listening

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun OverviewCheck(label: String, checked: Boolean, tag: String, modifier: Modifier = Modifier,
    onChange: (Boolean) -> Unit) {
    Row(modifier.clip(RoundedCornerShape(9.dp))
        .background(MaterialTheme.colorScheme.surfaceContainerLow)
        .testTag(tag).toggleable(checked, role = Role.Checkbox, onValueChange = onChange)
        .heightIn(min = 48.dp).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        Checkbox(checked = checked, onCheckedChange = null, modifier = Modifier.size(20.dp))
        Text(label, style = MaterialTheme.typography.labelLarge)
    }
}

/** Counts are computed after exclusions, type and search, but before the OR of status chips. */
@Composable
internal fun OverviewFilters(state: PronunciationOverviewState, counts: Map<PronunciationWorkQueue, Int>,
    onChange: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OverviewCheck("排除已完成", state.options.excludeCompleted, "pronunciation_exclude_completed", Modifier.weight(1f)) {
                state.changeOptions(state.options.copy(excludeCompleted = it)); onChange()
            }
            OverviewCheck("排除已放弃", state.options.excludeDeferred, "pronunciation_exclude_deferred", Modifier.weight(1f)) {
                state.changeOptions(state.options.copy(excludeDeferred = it)); onChange()
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().testTag("pronunciation_overview_statuses")) {
            val perLine = (maxWidth.value / (60f * LocalDensity.current.fontScale.coerceAtLeast(1f)))
                .toInt().coerceIn(1, PronunciationWorkQueue.entries.size)
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                PronunciationWorkQueue.entries.chunked(perLine).forEach { group ->
                    Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        group.forEach { queue ->
                            val chosen = queue in state.options.queues
                            val accent = stageColor(when (queue) {
                                PronunciationWorkQueue.RETRY -> "red"
                                PronunciationWorkQueue.NEW -> "new"
                                PronunciationWorkQueue.UPLOAD -> "recorded"
                                PronunciationWorkQueue.CHECK_SCORE -> "pending"
                                PronunciationWorkQueue.SCORED -> "green"
                            })
                            val fg = scoreInk(accent)
                            Column(Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(accent)
                                .then(if (chosen) Modifier.border(2.dp, fg, RoundedCornerShape(10.dp)) else Modifier)
                                .testTag("pronunciation_queue_" + queue.name)
                                .toggleable(chosen, role = Role.Checkbox) {
                                    val selected = state.options.queues
                                    state.changeOptions(state.options.copy(queues = if (it) selected + queue else selected - queue))
                                    onChange()
                                }.heightIn(min = 48.dp).padding(vertical = 3.dp),
                                verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(queue.label, color = fg, style = MaterialTheme.typography.labelSmall, maxLines = 2)
                                Text((if (chosen) "✓ " else "") + (counts[queue] ?: 0), color = fg,
                                    style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        repeat(perLine - group.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

@Composable
internal fun OverviewMenuButton(label: String, tag: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(modifier.clip(RoundedCornerShape(7.dp)).testTag(tag).clickable(role = Role.Button, onClick = onClick)
        .heightIn(min = 48.dp).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        Text(label, Modifier.weight(1f, fill = false), maxLines = 2, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        Icon(Icons.Filled.ArrowDropDown, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
    }
}

@Composable
internal fun OverviewViewMenu(state: PronunciationOverviewState, modifier: Modifier = Modifier, onChange: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        OverviewMenuButton("${state.layout.label} · ${state.sort.label}", "pronunciation_overview_view_options") { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Text("显示方式", Modifier.padding(horizontal = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelSmall)
            for (layout in PronunciationOverviewLayout.entries) {
                DropdownMenuItem(text = { Text(layout.label) }, trailingIcon = { if (state.layout == layout) Text("✓") },
                    modifier = Modifier.testTag("pronunciation_layout_" + layout.name).semantics { selected = state.layout == layout },
                    onClick = { state.changeLayout(layout); open = false; onChange() })
            }
            HorizontalDivider()
            Text("排序", Modifier.padding(horizontal = 12.dp, vertical = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelSmall)
            for (sort in PronunciationOverviewSort.entries) {
                DropdownMenuItem(text = { Text(sort.label) }, trailingIcon = { if (state.sort == sort) Text("✓") },
                    modifier = Modifier.testTag("pronunciation_sort_" + sort.name).semantics { selected = state.sort == sort },
                    onClick = { state.changeSort(sort); open = false; onChange() })
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChoiceLine(title: String, choices: List<Pair<String, String>>, selectedKey: String, tag: String,
    onSelect: (String) -> Unit) {
    Text(title, style = MaterialTheme.typography.titleSmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        choices.forEach { (key, label) ->
            FilterChip(selected = selectedKey == key, onClick = { onSelect(key) },
                modifier = Modifier.testTag(tag + key), label = { Text(label) })
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OverviewPracticeSheet(state: PronunciationOverviewState, onResultsChanged: () -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("练习方式", style = MaterialTheme.typography.titleLarge)
            ChoiceLine("题型", OverviewCorpus.entries.map { it.name to it.label }, state.corpus.name,
                "pronunciation_corpus_") { state.changeCorpus(OverviewCorpus.valueOf(it)); onResultsChanged() }
            ChoiceLine("出题顺序", listOf("ORDER" to "按总览顺序", "SHUFFLE" to "每轮打乱"),
                if (state.shuffle) "SHUFFLE" else "ORDER", "pronunciation_order_") { state.changeShuffle(it == "SHUFFLE") }
            ChoiceLine("怎么读", OverviewVoice.entries.map { it.name to it.label }, state.voice.name,
                "pronunciation_voice_") { state.changeVoice(OverviewVoice.valueOf(it)) }
            OverviewCheck("录完自动下一题", state.advanceAfterSave, "pronunciation_advance_after_save") { state.changeAdvance(it) }
            ChoiceLine("按上次录音筛选", listOf("" to "不限", "朗读" to "朗读", "跟读" to "跟读"),
                state.modeFilter, "recording_filter_") { state.modeFilter = it; onResultsChanged() }
            var causes by remember { mutableStateOf(false) }
            Box {
                TextButton(onClick = { causes = true }) {
                    Text("读错原因 · " + state.causeFilter.ifBlank { "不限" })
                    Icon(Icons.Filled.ArrowDropDown, "筛选读错原因")
                }
                DropdownMenu(expanded = causes, onDismissRequest = { causes = false }) {
                    for (label in listOf("") + ReadingCause.entries.filter { it != ReadingCause.CLEAR }.map { it.label }) {
                        DropdownMenuItem(text = { Text(label.ifBlank { "不限" }) }, onClick = {
                            causes = false; state.causeFilter = label; onResultsChanged()
                        })
                    }
                }
            }
            Text("只从总览当前显示的题目里出题。改这里不会改动录音、评分或题目状态。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(onClick = onDismiss, modifier = Modifier.align(Alignment.End).testTag("pronunciation_practice_options_done")) { Text("完成") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun OverviewManagementSheet(expression: Boolean, onToolsMode: (Boolean) -> Unit, words: Int, expressions: Int,
    actions: List<PronunciationOverviewAction>, busy: Boolean, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().testTag("pronunciation_overview_management").verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("题库与示范设置", style = MaterialTheme.typography.titleLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !expression, enabled = !busy, onClick = { onToolsMode(false) }, label = { Text("单词 $words") })
                FilterChip(selected = expression, enabled = !busy, onClick = { onToolsMode(true) }, label = { Text("表达 $expressions") })
            }
            for (action in actions) {
                val enabled = !busy && action.enabled
                val modifier = Modifier.fillMaxWidth().let { base ->
                    action.testTag?.let { base.testTag(it) } ?: base
                }
                if (action.checked != null) {
                    Row(modifier.clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerLow)
                        .toggleable(action.checked, enabled = enabled, role = Role.Switch) { action.run() }
                        .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(action.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        Switch(checked = action.checked, enabled = enabled, onCheckedChange = null)
                    }
                } else {
                    OutlinedButton(onClick = { onDismiss(); action.run() }, enabled = enabled,
                        modifier = modifier, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp)) {
                        Text(action.label)
                    }
                }
            }
            Text("总览里的上传和拉取评分同时处理单词、短句和短语。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) { Text("返回总览") }
        }
    }
}
