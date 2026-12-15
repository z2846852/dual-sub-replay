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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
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

private fun markedIpa(ipa: String, parts: List<String>, accent: Color) = buildAnnotatedString {
    append("/")
    append(ipa)
    append("/")
    for (part in parts.filter { it.isNotBlank() }.distinct()) {
        val i = ipa.indexOf(part)
        // Don't guess where to underline a fragment that occurred more than once.
        if (i >= 0 && i == ipa.lastIndexOf(part)) {
            addStyle(SpanStyle(color = accent, textDecoration = TextDecoration.Underline,
                fontWeight = FontWeight.SemiBold), i + 1, i + 1 + part.length)
        }
    }
}

@Composable
private fun PronunciationSample(
    title: String, ipa: String?, fallback: String, parts: List<String>, modifier: Modifier,
    enabled: Boolean, play: (() -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.small
    val available = play != null && enabled
    Surface(color = colors.surfaceVariant, shape = shape, modifier = modifier.clip(shape)
        .clickable(enabled = available, role = Role.Button, onClickLabel = "播放$title") { play?.invoke() }) {
        Column(Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (play != null) Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp),
                    tint = if (available) colors.primary else colors.onSurfaceVariant)
                Text(title, style = MaterialTheme.typography.labelMedium,
                    color = if (available) colors.primary else colors.onSurfaceVariant)
            }
            if (ipa == null) Text(fallback, style = MaterialTheme.typography.bodySmall)
            else Text(markedIpa(ipa, parts, colors.error), maxLines = 2, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
internal fun PronunciationComparisonStrip(
    word: String,
    heard: PronunciationHeard?,
    enabled: Boolean,
    playStandard: (() -> Unit)?,
    playOriginal: (() -> Unit)?,
    onOpen: () -> Unit,
) {
    val standards = pronunciationStandards(word)
    val differences = matchingPronunciationContrasts(standards.orEmpty(), heard)
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        PronunciationSample("标准美音", standards?.firstOrNull(), if (standards == null) "读取中…" else "词典暂无",
            differences.map { it.standardPart }, Modifier.weight(1f).fillMaxHeight(), enabled, playStandard)
        PronunciationSample("我的录音", heard?.ipa?.takeIf { heard.mode == "ipa_estimate" },
            if (playOriginal == null) "未录音" else heardLabel(heard), differences.map { it.heardPart },
            Modifier.weight(1f).fillMaxHeight(), enabled, playOriginal)
        TextButton(enabled = enabled, onClick = onOpen, contentPadding = PaddingValues(0.dp),
            modifier = Modifier.widthIn(min = 48.dp)) { Text("对照") }
    }
}

@Composable
internal fun PronunciationComparisonDialog(
    word: String,
    attemptLabel: String,
    heard: PronunciationHeard?,
    onClose: () -> Unit,
    playStandard: (() -> Unit)?,
    playOriginal: (() -> Unit)?,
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
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text("标准美音 IPA", style = MaterialTheme.typography.titleSmall)
                        if (standards.isNullOrEmpty()) Text(if (standards == null) "读取中…" else "本地词典暂无")
                        else standards.forEach { ipa ->
                            Text(markedIpa(ipa, differences.map { it.standardPart }, accent))
                        }
                        if (playStandard != null) TextButton(onClick = playStandard, enabled = !busy) { Text("听标准音") }
                    }
                    Column(Modifier.weight(1f)) {
                        Text("AI 听辨", style = MaterialTheme.typography.titleSmall)
                        if (heard?.mode == "ipa_estimate") {
                            Text(markedIpa(heard.ipa, differences.map { it.heardPart }, accent))
                            Text("原声听辨估计，非逐音素测量。", style = MaterialTheme.typography.bodySmall)
                        } else Text(heardLabel(heard))
                        if (playOriginal != null) TextButton(onClick = playOriginal, enabled = !busy) { Text("回听原录音") }
                    }
                }
                if (heard == null) Text("这次没有可核对的原声听辨音标。不用输入法文字或标准音标代填。")
                else if (heard.description.isNotBlank()) Text(heard.description)
                if (differences.isNotEmpty()) {
                    Text("标出的差异（含听辨依据）", color = accent, style = MaterialTheme.typography.titleSmall)
                    differences.forEach { segment ->
                        val from = segment.standardPart.takeIf { it.isNotBlank() }?.let { "/$it/" } ?: "未对应到标准音段"
                        val to = segment.heardPart.takeIf { it.isNotBlank() }?.let { "/$it/" } ?: "原音未辨出该段"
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
