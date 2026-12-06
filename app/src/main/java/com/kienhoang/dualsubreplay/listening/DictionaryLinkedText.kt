package com.kienhoang.dualsubreplay.listening

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp

/** Deliberately avoid platform regex initialization: Android ICU and JVM regex differ. */
internal fun dictionaryWordRanges(value: String): List<IntRange> {
    fun letter(c: Char) = c in 'A'..'Z' || c in 'a'..'z'
    fun connector(c: Char) = c == '\'' || c == '’' || c == '-'
    val ranges = mutableListOf<IntRange>()
    var index = 0
    while (index < value.length) {
        if (!letter(value[index])) {
            index++
            continue
        }
        val start = index++
        while (index < value.length) {
            if (letter(value[index])) {
                index++
            } else if (connector(value[index]) && index + 1 < value.length && letter(value[index + 1])) {
                index += 2
            } else {
                break
            }
        }
        ranges += start until index
    }
    return ranges
}

/** Keep paragraphs bounded; unusually long original entries must not create one huge layout. */
internal fun dictionaryDisplayChunks(
    value: String,
    limit: Int = 1024,
): List<String> {
    require(limit >= 2)
    val chunks = mutableListOf<String>()
    var start = 0
    while (start < value.length) {
        val end = start + minOf(limit, value.length - start)
        var split = end
        if (end < value.length) {
            for (at in end - 1 downTo start + limit / 2) {
                if (value[at].isWhitespace()) {
                    split = at + 1
                    break
                }
            }
            if (value[split - 1].isHighSurrogate() && value[split].isLowSurrogate()) split--
        }
        chunks += value.substring(start, split)
        start = split
    }
    return chunks
}

/** One text layout per paragraph chunk; every word remains a tappable inline link. */
@Composable
internal fun DictionaryLinkedText(
    value: String,
    open: (String) -> Unit,
) {
    val onOpen by rememberUpdatedState(open)
    val color = MaterialTheme.colorScheme.primary
    val content =
        remember(value, color) {
            val style = TextLinkStyles(style = SpanStyle(color = color))
            dictionaryDisplayChunks(value).map { chunk ->
                buildAnnotatedString {
                    var start = 0
                    for (range in dictionaryWordRanges(chunk)) {
                        append(chunk.substring(start, range.first))
                        val word = chunk.substring(range)
                        withLink(LinkAnnotation.Clickable(word, style) { onOpen(word) }) { append(word) }
                        start = range.last + 1
                    }
                    append(chunk.substring(start))
                }
            }
        }
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        content.forEach { Text(it) }
    }
}
