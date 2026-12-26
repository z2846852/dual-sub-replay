package com.kienhoang.dualsubreplay.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kienhoang.dualsubreplay.data.KnownWordsRepository
import com.kienhoang.dualsubreplay.data.LearningWordSelection
import com.kienhoang.dualsubreplay.data.SavedWord
import com.kienhoang.dualsubreplay.data.knownWordKey
import com.kienhoang.dualsubreplay.data.knownWordLanguage
import com.kienhoang.dualsubreplay.listening.LtwfOriginalCache
import com.kienhoang.dualsubreplay.listening.OfflineDictionaryCache
import com.kienhoang.dualsubreplay.listening.dictionaryWord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Evidence from existing local stores; opening a subtitle word does not count as a new encounter. */
@Composable
internal fun SubtitleWordEvidence(
    selection: LearningWordSelection,
    savedWords: List<SavedWord>,
) {
    if (selection.isPhrase || knownWordLanguage(selection.wordLanguage) != "en") return
    val word = knownWordKey(selection.token) ?: return
    val surface = knownWordKey(selection.token.text) ?: word
    val context = LocalContext.current.applicationContext
    val chinese = LocalConfiguration.current.locales[0].language == "zh"
    val repository = remember(context) { KnownWordsRepository.get(context) }
    val knownState = remember(repository) { repository.words("en") }
    val seenState = remember(repository) { repository.seen("en") }
    val known by knownState.collectAsStateWithLifecycle()
    val seen by seenState.collectAsStateWithLifecycle()
    val localHistory = remember(savedWords, word, surface) { matchingSavedWords(savedWords, word, surface) }
    val dictionary by produceState<SubtitleDictionaryEvidence?>(null, context, word, surface) {
        value = null
        value = withContext(Dispatchers.IO) { readSubtitleDictionaries(context, listOf(word, surface).distinct()) }
    }

    Column(
        modifier = Modifier.testTag("subtitle_word_evidence"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            if (chinese) "我的学习记录" else "My learning record",
            style = MaterialTheme.typography.titleSmall,
        )
        Text(historyLabel(known, seen, localHistory, word, surface, chinese), style = MaterialTheme.typography.bodySmall)
        Text(dictionaryLabel(dictionary, chinese), style = MaterialTheme.typography.bodySmall)
        localHistory
            .filter { it.sentence.isNotBlank() }
            .distinctBy { listOf(it.videoId, it.startMs, it.sentence) }
            .take(3)
            .forEach { example ->
                val sentence = example.sourceTitle?.takeIf { it.isNotBlank() }?.let { "${example.sentence} · $it" } ?: example.sentence
                Text(
                    sentence,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
    }
}

private fun matchingSavedWords(
    words: List<SavedWord>,
    base: String,
    surface: String,
): List<SavedWord> =
    words.filter {
        knownWordLanguage(it.wordLanguage) == "en" &&
            (knownWordKey(it.word) == base || knownWordKey(it.word) == surface)
    }

private fun historyLabel(
    known: Set<String>,
    seen: Map<String, Int>,
    saved: List<SavedWord>,
    base: String,
    surface: String,
    chinese: Boolean,
): String {
    val isKnown = base in known || surface in known
    // The tracker canonicalizes tokens. Allow legacy surface-only counts without summing both.
    val count = seen[base] ?: seen[surface]
    return if (chinese) {
        listOf(
            if (isKnown) "已标记为认识" else "未标记为认识",
            when {
                count != null -> "自动识词计数 $count 次"
                isKnown -> "已认识，不再累计遇见次数"
                else -> "暂无遇见计数"
            },
            if (saved.isEmpty()) "未收藏" else "已收藏 ${saved.size} 条",
        ).joinToString(" · ")
    } else {
        listOf(
            if (isKnown) "Marked known" else "Not marked known",
            when {
                count != null -> "$count tracked encounters"
                isKnown -> "Known words are no longer counted"
                else -> "No encounter count available"
            },
            if (saved.isEmpty()) "Not saved" else "${saved.size} saved",
        ).joinToString(" · ")
    }
}

private data class SubtitleDictionaryEvidence(
    val sources: List<String>,
    val goals: List<String>,
    val anyInstalled: Boolean,
    val readFailure: Boolean,
)

private fun readSubtitleDictionaries(
    context: Context,
    words: List<String>,
): SubtitleDictionaryEvidence {
    val offlineResult = runCatching { OfflineDictionaryCache(context).use { it.readSnapshot() } }
    val offline = offlineResult.getOrNull()
    val originalResult = runCatching { LtwfOriginalCache(context).read() }
    val original = originalResult.getOrNull()
    val searchKeys = words.map(::dictionaryWord).toSet()
    val hits = offline?.let { dictionary -> words.flatMap { dictionary.lookup(it) }.distinctBy { it.id } }.orEmpty()
    val goalKeys = searchKeys + hits.map { dictionaryWord(it.word) }
    val offlineGoals = offline?.goals.orEmpty().filter { goal -> goal.members.any { dictionaryWord(it) in goalKeys } }
    val originalGoals =
        original?.goals().orEmpty().filter { goal ->
            original?.records(goal.id)?.any { row -> row.aliases.any { it in searchKeys } } == true
        }
    return SubtitleDictionaryEvidence(
        sources =
            listOfNotNull(
                offline?.version?.takeIf { hits.isNotEmpty() && it.isNotBlank() }?.let { "English · $it" },
            ),
        goals = (offlineGoals + originalGoals).map { it.title }.distinct(),
        anyInstalled = !offline?.version.isNullOrBlank() || original?.lessons?.isNotEmpty() == true || original?.index?.isNotEmpty() == true,
        readFailure = offlineResult.isFailure || originalResult.isFailure,
    )
}

private fun dictionaryLabel(
    evidence: SubtitleDictionaryEvidence?,
    chinese: Boolean,
): String {
    val hits = evidence?.let { (it.sources + it.goals).distinct() }.orEmpty()
    return when {
        evidence == null -> if (chinese) "正在查本机词典…" else "Checking local dictionaries…"
        hits.isNotEmpty() -> (if (chinese) "收录： " else "In: ") + hits.joinToString(" · ")
        evidence.readFailure -> if (chinese) "暂时无法读取本机词典" else "Local dictionary unavailable"
        !evidence.anyInstalled -> if (chinese) "本机还没有离线词典" else "No offline dictionary installed"
        else -> if (chinese) "本机词典或词表未收录" else "Not listed in your local dictionaries"
    }
}
