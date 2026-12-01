package com.kienhoang.dualsubreplay.listening

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun ListeningWeaknessDialog(
    library: WeaknessLibrary,
    onSpecialized: (WeaknessItem) -> Unit,
    initialTab: String = "全部",
    initialFocusId: String? = null,
    materials: List<ListeningPack>,
    busy: Boolean,
    syncStatus: String,
    onRefresh: () -> Unit,
    onPlay: (WeaknessExample) -> Unit,
    onReview: (WeaknessItem, WeaknessExample?, Int, String, Boolean) -> Unit,
    onOpenMaterial: (ListeningPack) -> Unit,
    onClose: () -> Unit,
) {
    var tab by remember(initialTab) { mutableStateOf(initialTab) }
    var query by remember { mutableStateOf("") }
    var selected by remember(initialFocusId) { mutableStateOf(initialFocusId) }
    var exercise by remember { mutableStateOf<WeaknessItem?>(null) }
    var example by remember { mutableStateOf<WeaknessExample?>(null) }
    var answer by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<Boolean?>(null) }
    var played by remember { mutableStateOf(false) }
    val due = library.items.filter { it.due && !it.inputOnly && AdaptivePlanner.weaknessTasks(it).isNotEmpty() }
    fun begin(item: WeaknessItem) {
        exercise = item
        example = if (item.key.type == "expression") null
            else if (item.examples.isEmpty()) null
            else item.examples[(item.memory?.reviews ?: 0) % item.examples.size]
        answer = ""
        result = null
        played = false
    }
    val active = exercise
    if (active != null) {
        val target = example
        val expected = target?.line?.en ?: active.key.expected
        val expression = active.key.type == "expression"
        val canCheck = if (expression) active.prompt.isNotBlank() else target != null && played
        AlertDialog(
            onDismissRequest = { exercise = null },
            title = { Text("知识点复习") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (expression) {
                        Text(active.prompt.ifBlank { "缺少中文提示，暂不能独立测试。" })
                        Text("与指定参考表达对照，不自动判断所有合法同义句。", style = MaterialTheme.typography.bodySmall)
                    } else if (target != null) {
                        Text(if (active.evidence.any { it.lineKey == target.key }) "原句复习" else "其他语境练习")
                        TextButton(onClick = { played = true; onPlay(target) }) { Text("播放 / 重听") }
                    } else Text("暂无可播放例句，请先同步课程或专项教材。")
                    OutlinedTextField(value = answer, onValueChange = { answer = it.take(1000) },
                        label = { Text("输入英文") }, enabled = result == null,
                        modifier = Modifier.fillMaxWidth())
                    if (result != null) {
                        Text(if (result == true) "与参考答案匹配" else "与参考答案有差异",
                            color = if (result == true) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                        Text(expected)
                        if (expression && result == false) Text("若你的同义表达也成立，可选择不计成绩。")
                    }
                }
            },
            confirmButton = {
                if (result == null) Button(enabled = canCheck && answer.isNotBlank(), onClick = {
                    result = ListeningRecallCheck.compare(expected, answer, target?.pack?.kind == SITCOM_PACK_KIND).let { it.perfect || it.softPass }
                    if (!expression || result == true) onReview(active, target, if (result == true) 3 else 1, answer, result == true)
                }) { Text("核对") }
                else Button(onClick = {
                    if (expression && result == false) onReview(active, target, 1, answer, false)
                    exercise = null
                    selected = null
                }) { Text(if (expression && result == false) "确认为错误" else "完成") }
            },
            dismissButton = { TextButton(onClick = { exercise = null }) { Text(if (expression && result == false) "不计成绩" else "返回") } },
        )
        return
    }
    val detail = library.items.firstOrNull { it.key.id == selected }
    if (detail != null) {
        AlertDialog(onDismissRequest = { selected = null }, title = { Text(detail.key.label + " · 详情") },
            text = {
                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 480.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        Text(detail.key.expected.ifBlank { "（无）" } + " → " + detail.key.observed.ifBlank { "（漏听）" },
                            style = MaterialTheme.typography.titleLarge)
                        Text(if (detail.suggested) "AI 提供的候选，尚未确认" else
                            detail.evidence.size.toString() + " 条错误证据 · " +
                                detail.evidence.map { it.date.take(10) }.distinct().size + " 天")
                        Text(if(detail.inputOnly) "不进入训练队列" else if(!detail.reviewable) "待补充材料" else if (detail.due) "待复习" else "已安排下次复习")
                        val causes = detail.evidence.flatMap { it.causes }.toSet()
                        if(causes.isNotEmpty()) Text("自评原因："+RecallCauses.display(causes),style=MaterialTheme.typography.bodySmall)
                        if(detail.inputOnly) Text("仅输入/拼写问题，保留历史，不进入自动专项队列。")
                        if (detail.note.isNotBlank()) Text(detail.note)
                        if (detail.key.type in setOf("replace","missing","extra","sentence"))
                            Text("文本差异不等同于听辨或发音原因。", style = MaterialTheme.typography.bodySmall)
                    }
                    items(detail.evidence.take(30)) { row ->
                        HorizontalDivider()
                        Text(row.date.take(16).replace("T", " "), style = MaterialTheme.typography.labelSmall)
                        Text(row.reference)
                        Text(row.answer.ifBlank { "（未复述）" }, color = MaterialTheme.colorScheme.error)
                        if(row.causes.isNotEmpty()) Text("自评："+RecallCauses.display(row.causes),
                            color=MaterialTheme.colorScheme.primary,style=MaterialTheme.typography.labelSmall)
                        if (row.inferredReference) Text("旧记录：原句取自当前语料", style = MaterialTheme.typography.labelSmall)
                    }
                    item { Text("关联语料", style = MaterialTheme.typography.titleSmall) }
                    items(detail.examples) { row ->
                        TextButton(onClick = { onPlay(row) }) { Text("▶ " + row.line.en) }
                    }
                }
            },
            confirmButton = { Button(enabled = !detail.inputOnly && AdaptivePlanner.weaknessTasks(detail).isNotEmpty(),
                onClick = { onSpecialized(detail) }) { Text("按错因专项训练") } },
            dismissButton = { TextButton(onClick = { selected = null }) { Text("返回") } })
        return
    }
    AlertDialog(onDismissRequest = onClose, title = { Text("个人英语弱点库") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text("知识点 " + library.items.size + " · 到期 " + due.size + " · 已安排 " + library.items.count { !it.due })
                Text("本地规则归纳；AI 候选与真实错误分开。", style = MaterialTheme.typography.bodySmall)
                if (busy) Text("正在同步…", style = MaterialTheme.typography.bodySmall)
                else if (syncStatus.isNotBlank()) Text(syncStatus, style = MaterialTheme.typography.bodySmall)
                val unavailable = library.items.count { !it.reviewable }
                if (unavailable > 0) Text("另有 " + unavailable + " 项缺少复习材料。", style = MaterialTheme.typography.bodySmall)
                if (library.missingReferences > 0) Text("另有 " + library.missingReferences + " 条历史缺原句，未归纳。", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { tab = "全部" }) { Text("知识点") }
                    TextButton(onClick = { tab = "教材" }) { Text("专项教材") }
                    TextButton(onClick = { tab = "Raw" }) { Text("Raw") }
                }
                if (tab !in setOf("教材","Raw")) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf("全部","到期","候选").forEach { t ->
                            FilterChip(selected = tab == t, onClick = { tab = t }, label = { Text(t) })
                        }
                    }
                    OutlinedTextField(value = query, onValueChange = { query = it.take(100) },
                        label = { Text("搜索单词 / 类型") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 350.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    when (tab) {
                        "教材" -> {
                            items(materials, key = { it.id }) { pack ->
                                Column(Modifier.fillMaxWidth().clickable { onOpenMaterial(pack) }.padding(6.dp)) {
                                    Text(pack.title, style = MaterialTheme.typography.titleSmall)
                                    Text(materialKindLabel(pack.kind) + " · " + pack.lines.size + " 句", style = MaterialTheme.typography.labelSmall)
                                }
                                HorizontalDivider()
                            }
                            if (materials.isEmpty()) item { Text("还没有专项教材，请同步 English。") }
                        }
                        "Raw" -> {
                            item { Text("原始表达待审核，不自动判错。") }
                            items(library.rawNotes, key = { it.optString("id") }) { note ->
                                Text(note.optString("text"))
                                Text(note.optString("created_at").take(16), style = MaterialTheme.typography.labelSmall)
                                HorizontalDivider()
                            }
                        }
                        else -> {
                            val visible = library.items.filter { (tab != "到期" || it.due) &&
                                (tab != "候选" || it.suggested) &&
                                (query.isBlank() || (it.key.expected + " " + it.key.observed + " " + it.key.label).contains(query, true)) }
                            items(visible, key = { it.key.id }) { item ->
                                Column(Modifier.fillMaxWidth().clickable { selected = item.key.id }.padding(5.dp)) {
                                    Text(item.key.expected.ifBlank { "（无）" } + " → " + item.key.observed.ifBlank { "（漏听）" },
                                        style = MaterialTheme.typography.titleSmall)
                                    Text(item.key.label + " · " + (if (item.suggested) "待验证" else item.evidence.size.toString() + " 条证据") +
                                        " · " + if(item.inputOnly) "仅输入问题" else if(!item.reviewable) "待补充材料" else if (item.due) "到期" else "已安排", style = MaterialTheme.typography.labelSmall)
                                }
                                HorizontalDivider()
                            }
                            if (visible.isEmpty()) item { Text("没有匹配的知识点。") }
                        }
                    }
                }
            }
        },
        confirmButton = {
            val next = due.firstOrNull()
            Button(enabled = next != null, onClick = { next?.let(onSpecialized) }) { Text("复习到期弱点") }
        },
        dismissButton = {
            Row {
                TextButton(enabled = !busy, onClick = onRefresh) { Text("同步") }
                TextButton(onClick = onClose) { Text("关闭") }
            }
        })
}
