package com.kienhoang.dualsubreplay.listening

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun PracticeTopBar(position: String?, ready: Boolean, toOverview: () -> Unit, cancel: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("发音消消乐", style = MaterialTheme.typography.titleMedium)
            if (!position.isNullOrBlank()) Text(position, style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (cancel != null) TextButton(onClick = cancel) { Text("停止") }
        TextButton(enabled = ready, onClick = toOverview,
            modifier = Modifier.testTag("pronunciation_open_overview")) { Text("返回总览") }
    }
}

// The store is read only on explicit request, on IO, and at most once per mounted practice screen.
@Composable
internal fun rememberPracticeLexicon(): Lazy<DictionarySnapshot> {
    val context = LocalContext.current.applicationContext
    return remember(context) { lazy { OfflineDictionaryCache(context).use { it.readSnapshot() } } }
}

@Composable
internal fun PracticeMeaning(prompt: String, lexicon: Lazy<DictionarySnapshot>, enabled: Boolean, supplied: String? = null) {
    var revealed by remember(prompt) { mutableStateOf(false) }
    if (!revealed) {
        TextButton(enabled = enabled, onClick = { revealed = true },
            modifier = Modifier.testTag("pronunciation_show_meaning")) { Text("查看意思") }
        return
    }
    val immediate = remember(prompt, supplied) {
        exactPracticeMeaning(prompt, supplied,
            starter = { word ->
                coreStarterLines.firstOrNull { it.word == word }?.let {
                    listOfNotNull(it.meaning, core360StarterChinese[word]).joinToString("\n")
                }
            }, dictionary = { emptyList() })
    }
    val meaning by produceState<String?>(immediate, prompt, lexicon, immediate) {
        if (immediate != null) {
            value = immediate
            return@produceState
        }
        value = try {
            withContext(Dispatchers.IO) {
                exactPracticeMeaning(prompt, supplied, starter = { null },
                    dictionary = { key -> lexicon.value.lookup(key).flatMap { entry -> entry.senses.map { it.definition } } })
            } ?: "当前离线词典未收录这条释义。"
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { "本机词典暂时无法读取。" }
    }
    Text(meaning ?: "正在读取本机释义…", modifier = Modifier.fillMaxWidth().testTag("pronunciation_meaning")
        .padding(vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)
}

@Composable
internal fun PracticeStepBar(
    previous: (() -> Unit)?, nextUnrecorded: (() -> Unit)?, next: (() -> Unit)?,
    cancel: (() -> Unit)? = null, nextPractice: (() -> Unit)? = null,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { previous?.invoke() }, enabled = previous != null, modifier = Modifier.weight(1f).testTag("pronunciation_step_previous")) { Text("上一条") }
        val reviewInstead = nextUnrecorded == null && nextPractice != null
        TextButton(onClick = { (nextUnrecorded ?: nextPractice)?.invoke() }, enabled = nextUnrecorded != null || reviewInstead,
            modifier = Modifier.weight(1.4f).testTag(if (reviewInstead) "pronunciation_step_practice" else "pronunciation_step_unrecorded")) {
            Text(if (reviewInstead) "下个待练" else "下一个未录")
        }
        TextButton(onClick = { (cancel ?: next)?.invoke() }, enabled = cancel != null || next != null,
            modifier = Modifier.weight(1f).testTag("pronunciation_step_next")) { Text(if (cancel == null) "下一条" else "取消") }
    }
}

@Composable
internal fun PracticeNotice(notice: String) {
    // A verbose upload notice is not part of the repeat/record loop. Only events on this item
    // get a status line here; the overview owns counts and exchange management.
    Box(Modifier.fillMaxWidth().height(34.dp)) {
        if (notice.isNotBlank()) Text(notice, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .semantics { liveRegion = LiveRegionMode.Polite })
    }
}
