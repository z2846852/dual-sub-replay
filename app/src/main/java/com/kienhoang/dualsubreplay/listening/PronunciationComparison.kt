package com.kienhoang.dualsubreplay.listening

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.kienhoang.dualsubreplay.data.EnglishIpa
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
private fun pronunciationStandards(word: String): List<String>? {
    val revision by EnglishIpa.revision.collectAsState()
    var waited by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { EnglishIpa.awaitReady(timeoutMs = 2000) }
        waited = true
    }
    return remember(word, revision, waited) {
        if (revision == 0 && !waited) null else pronunciationIpaVariants(EnglishIpa.of(word))
    }
}

private fun heardLabel(heard: PronunciationHeard?): String = when (heard?.mode) {
    "ipa_estimate" -> "/" + heard.ipa + "/"
    "approximate" -> "仅有听感描述"
    "uncertain" -> "音标无法确认"
    else -> "未听辨"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PronunciationSamples(
    title: String, ipa: String?, fallback: String, parts: List<String>, useKk: Boolean,
    standard: Boolean, enabled: Boolean, play: (() -> Unit)?, playPhone: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val symbols = remember(ipa, useKk, standard, parts) {
        ipa?.let { pronunciationSymbols(it, useKk, standard, parts) }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Column(Modifier.width(64.dp).heightIn(min = 38.dp).clip(MaterialTheme.shapes.small)
            .then(if (play != null) Modifier.clickable(enabled = enabled, role = Role.Button,
                onClickLabel = "播放$title", onClick = play) else Modifier),
            verticalArrangement = Arrangement.Center) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (play != null) Icon(Icons.Filled.PlayArrow, null, Modifier.size(14.dp),
                    tint = if (enabled) colors.primary else colors.onSurfaceVariant)
                Text(title, style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    color = if (play != null && enabled) colors.primary else colors.onSurfaceVariant)
            }
            if (useKk && symbols?.notation == "IPA") Text("原 IPA", style = MaterialTheme.typography.labelSmall)
        }
        if (symbols == null) Text(fallback, style = MaterialTheme.typography.bodySmall)
        else FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            symbols.phones.forEach { phone ->
                val sample = phone.sample
                val style = MaterialTheme.typography.bodyLarge
                val tone = if (phone.contrast) colors.error else if (sample != null) colors.primary else colors.onSurface
                Box(Modifier.heightIn(min = 34.dp).clip(MaterialTheme.shapes.extraSmall)
                    .then(if (sample != null) Modifier.widthIn(min = 26.dp)
                        .clickable(enabled, role = Role.Button, onClickLabel = "播放音素示范 ${phone.text}") { playPhone(sample) }
                    else Modifier), contentAlignment = Alignment.Center) {
                    Text(phone.text, color = tone, style = style,
                        fontWeight = if (phone.contrast) FontWeight.SemiBold else FontWeight.Medium,
                        textDecoration = if (sample != null) TextDecoration.Underline else null)
                }
            }
        }
    }
}

@Composable
private fun PronunciationPairedRows(
    standards: List<String>?,
    heard: PronunciationHeard?,
    enabled: Boolean,
    useKk: Boolean,
    playStandard: (() -> Unit)?,
    playOriginal: (() -> Unit)?,
    playPhone: (String) -> Unit,
    showVariants: Boolean,
) {
    val differences = matchingPronunciationContrasts(standards.orEmpty(), heard)
    PronunciationSamples("标准音", standards?.firstOrNull(), if (standards == null) "读取中…" else "词典暂无",
        differences.map { it.standardPart }, useKk, standard = true, enabled, playStandard, playPhone)
    PronunciationSamples("原录音", heard?.ipa?.takeIf { heard.mode == "ipa_estimate" },
        if (playOriginal == null) "未录音" else heardLabel(heard), differences.map { it.heardPart },
        useKk, standard = false, enabled, playOriginal, playPhone)
    if (showVariants) standards.orEmpty().drop(1).forEach { variant ->
        PronunciationSamples("其他读法", variant, "", differences.map { it.standardPart },
            useKk, standard = true, enabled, null, playPhone)
    }
}

@Composable
internal fun PronunciationComparisonStrip(
    word: String,
    heard: PronunciationHeard?,
    enabled: Boolean,
    useKk: Boolean,
    onNotation: () -> Unit,
    playStandard: (() -> Unit)?,
    playOriginal: (() -> Unit)?,
    playPhone: (String) -> Unit,
    onOpen: () -> Unit,
) {
    val standards = pronunciationStandards(word)
    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 8.dp, vertical = 2.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("点音素试听", Modifier.weight(1f), style = MaterialTheme.typography.labelSmall)
                ComparisonAction(if (useKk) "KK ⇄" else "IPA ⇄", enabled, onNotation)
                ComparisonAction("对照", enabled, onOpen)
            }
            PronunciationPairedRows(standards, heard, enabled, useKk, playStandard, playOriginal, playPhone, showVariants = false)
        }
    }
}

@Composable
private fun ComparisonAction(text: String, enabled: Boolean, action: () -> Unit) {
    Box(Modifier.heightIn(min = 36.dp).widthIn(min = 48.dp).clip(MaterialTheme.shapes.small)
        .clickable(enabled = enabled, role = Role.Button, onClick = action),
        contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.labelLarge,
            color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun PronunciationComparisonDialog(
    word: String,
    attemptLabel: String,
    heard: PronunciationHeard?,
    onClose: () -> Unit,
    useKk: Boolean,
    onNotation: () -> Unit,
    playStandard: (() -> Unit)?,
    playOriginal: (() -> Unit)?,
    playPhone: (String) -> Unit,
    playbackNotice: String,
    syncThisBatch: (() -> Unit)?,
    syncText: String,
    busy: Boolean,
) {
    val standards = pronunciationStandards(word)
    val differences = matchingPronunciationContrasts(standards.orEmpty(), heard)
    val accent = MaterialTheme.colorScheme.error
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(word + " · 发音对照") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (attemptLabel.isNotBlank()) Text(attemptLabel, style = MaterialTheme.typography.labelSmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("上：美音参考 · 下：AI 听辨", Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
                    TextButton(onClick = onNotation, enabled = !busy) { Text(if (useKk) "KK ⇄" else "IPA ⇄") }
                }
                Column {
                    PronunciationPairedRows(standards, heard, !busy, useKk, playStandard, playOriginal, playPhone, showVariants = true)
                }
                if (playbackNotice.isNotBlank()) Text(playbackNotice, style = MaterialTheme.typography.bodySmall)
                Text("左侧放 Google 整词或原录音。带线音素放真人示范，不截取你的录音。", style = MaterialTheme.typography.bodySmall)
                if (useKk) Text("KK 只换常见美音记法；不能对应的听辨标为原 IPA。", style = MaterialTheme.typography.bodySmall)
                if (heard == null) Text("这次没有可核对的原声听辨音标。不用输入法文字或标准音标代填。")
                else if (heard.description.isNotBlank()) Text(heard.description)
                if (differences.isNotEmpty()) {
                    Text("标出的差异（含听辨依据）", color = accent, style = MaterialTheme.typography.titleSmall)
                    differences.forEach { segment ->
                        val from = segment.standardPart.takeIf { it.isNotBlank() }
                            ?.let { pronunciationSymbols(it, useKk, standard = true).formatted } ?: "未对应到标准音段"
                        val to = segment.heardPart.takeIf { it.isNotBlank() }
                            ?.let { pronunciationSymbols(it, useKk, standard = false).formatted } ?: "原音未辨出该段"
                        Text("$from → $to", color = accent, style = MaterialTheme.typography.labelLarge)
                        Text(segment.evidence, style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (syncThisBatch != null) TextButton(onClick = syncThisBatch, enabled = !busy) { Text("同步本批听辨") }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (syncText.isNotBlank()) Text(syncText, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("关闭") } },
    )
}
