package dev.terncode.design.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import dev.terncode.design.text.AskedText
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import java.util.Locale

/**
 * What a request asks to allow (T3's `ApprovalTextScroll`): a box of its own that scrolls, so that the buttons stay in
 * sight. A character that does not draw has its name in amber; of a very long text the middle is left out, and that is said.
 */
@Composable
fun AskedBox(theme: Theme, text: String, modifier: Modifier = Modifier, mark: String = "") {
    val asked = remember(text) { AskedText.of(text) }
    Column(modifier) {
        Scroll(theme, asked.head, mark, fromEnd = false)
        if (asked.hidden == 0) return@Column
        Text(hiddenWords(asked.hidden), Type.labelS, theme.status.warning, Modifier.padding(vertical = 8.dp))
        Scroll(theme, asked.tail, "", fromEnd = true)
    }
}

/** T3's words. */
internal fun hiddenWords(count: Int): String {
    val n = String.format(Locale.getDefault(), "%,d", count)
    return "… $n " + (if (count == 1) "character in the middle is not shown." else "characters in the middle are not shown.") + " The text ends with:"
}

@Composable
private fun Scroll(theme: Theme, text: String, mark: String, fromEnd: Boolean) {
    val pieces = remember(text) { askedPieces(text) }
    val style = remember(theme) { Type.codeBlock.copy(color = theme.text.primary) }
    Box(Modifier.fillMaxWidth().surface(theme.bg.inset, theme.stroke.subtle, Radius.input).padding(1.dp)) {
        LazyColumn(
            Modifier.heightIn(max = 160.dp).padding(horizontal = 12.dp, vertical = 10.dp),
            rememberLazyListState(if (fromEnd) pieces.lastIndex else 0, if (fromEnd) Int.MAX_VALUE / 2 else 0),
        ) {
            items(pieces.size) { i ->
                val words = remember(theme, pieces) {
                    buildAnnotatedString {
                        if (i == 0 && mark.isNotEmpty()) withStyle(SpanStyle(theme.text.tertiary)) { append(mark) }
                        for (p in AskedText.parts(pieces[i])) if (p.named) withStyle(SpanStyle(theme.status.warning)) { append(p.text) } else append(p.text)
                    }
                }
                BasicText(words, Modifier.fillMaxWidth(), style)
            }
        }
    }
}

private const val PIECE = 4_000

/** A long text in pieces of whole lines, so that not all of it is laid out at once; a line is parted only where it is longer than a piece. */
internal fun askedPieces(text: String): List<String> {
    val out = ArrayList<String>()
    var from = 0
    while (text.length - from > PIECE) {
        val line = text.lastIndexOf('\n', from + PIECE - 1)
        if (line > from) {
            out += text.substring(from, line)
            from = line + 1
            continue
        }
        val to = from + PIECE - if (Character.isLowSurrogate(text[from + PIECE]) && Character.isHighSurrogate(text[from + PIECE - 1])) 1 else 0
        out += text.substring(from, to)
        from = to
    }
    out += text.substring(from)
    return out
}
