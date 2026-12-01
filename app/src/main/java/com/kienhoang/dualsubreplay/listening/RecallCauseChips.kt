package com.kienhoang.dualsubreplay.listening

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

@Composable
internal fun RecallCauseChips(
    sourceId: String,
    targets: List<WeaknessKey>,
    scopes: Map<String,Set<String>>,
    onSet: (String,WeaknessKey?,Set<String>) -> Unit,
    enabled: Boolean = true,
) {
    var targetId by remember(sourceId) { mutableStateOf(targets.singleOrNull()?.id.orEmpty()) }
    val target = targets.firstOrNull { it.id == targetId }
    val selected = scopes[target?.id.orEmpty()].orEmpty()
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("哪里卡住了？（可多选，再点取消）",style=MaterialTheme.typography.labelMedium)
        if(targets.isNotEmpty()) {
            FlowRow(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                FilterChip(selected=target==null,onClick={targetId=""},label={Text("整句")},enabled=enabled)
                targets.forEach { key ->
                    FilterChip(selected=target?.id==key.id,onClick={targetId=key.id},enabled=enabled,
                        label={Text(RecallCauses.targetLabel(key) + if(scopes[key.id].orEmpty().isNotEmpty()) " ✓" else "")})
                }
            }
        }
        FlowRow(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
            RecallCauses.labels.forEach { (id,label) ->
                FilterChip(selected=id in selected,enabled=enabled,
                    onClick={onSet(sourceId,target,RecallCauses.changed(selected,id))},
                    modifier=Modifier.testTag("recall_cause_" + id),
                    label={Text(label,style=MaterialTheme.typography.labelSmall)})
            }
        }
        if(scopes.values.any { it.isNotEmpty() }) Text("已标记："+RecallCauses.display(RecallCauses.combined(scopes)),
            style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.primary)
    }
}
