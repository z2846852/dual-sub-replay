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

private val dictionaryClickableWord = Regex("[A-Za-z]+(?:['’\u002D][A-Za-z]+)*")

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
                    for (match in dictionaryClickableWord.findAll(chunk)) {
                        append(chunk.substring(start, match.range.first))
                        val word = match.value
                        withLink(LinkAnnotation.Clickable(word, style) { onOpen(word) }) { append(word) }
                        start = match.range.last + 1
                    }
                    append(chunk.substring(start))
                }
            }
        }
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        content.forEach { Text(it) }
    }
}
