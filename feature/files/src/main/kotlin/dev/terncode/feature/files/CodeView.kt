package dev.terncode.feature.files

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.markdown.highlight.Highlight
import dev.terncode.markdown.highlight.Highlighter
import dev.terncode.markdown.highlight.Language
import dev.terncode.markdown.highlight.Inks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** More of a line nobody reads; measured whole it would hold up the screen. */
private const val LONGEST = 4_000

/** Text in pieces of so many lines: a piece is measured only when it is seen. */
internal const val PIECE = 40

internal class Piece(val first: Int, val text: String)

internal fun piecesOf(text: String): List<Piece> = text.replace("\r\n", "\n").replace("\t", "    ").split('\n').map { if (it.length > LONGEST) it.take(LONGEST) + " … (${it.length} characters)" else it }.chunked(PIECE).mapIndexed { i, lines -> Piece(i * PIECE + 1, lines.joinToString("\n")) }

/** The language of a file by its name; null: plain. */
internal fun languageOf(name: String): Language? = when (name.lowercase()) {
    "dockerfile", "makefile" -> Language.of("sh")
    else -> Language.of(name.substringAfterLast('.', "").lowercase())
}

@Stable
private class Sideways {
    var x by mutableFloatStateOf(0f)
    var widest by mutableIntStateOf(0)
    var room = 0
    val state = ScrollableState { d ->
        val to = (x - d).coerceIn(0f, maxOf(0f, (widest - room).toFloat()))
        (x - to).also { x = to }
    }
}

/** Code with numbers, coloured as soon as that is done. [line]: where to begin; marked. [picks]: a tap picks a line and no words are selected. */
@Composable
internal fun CodeView(theme: Theme, text: String, name: String, wrap: Boolean, line: Int, modifier: Modifier, list: LazyListState = rememberLazyListState(), picks: LinePicks? = null) {
    val pieces = remember(text) { piecesOf(text) }
    var colours by remember(text, name) { mutableStateOf<Array<Highlight?>>(arrayOfNulls(pieces.size)) }
    LaunchedEffect(text, name) {
        val language = languageOf(name) ?: return@LaunchedEffect
        if (text.length > MOST_COLOURED) return@LaunchedEffect
        colours = withContext(Dispatchers.Default) {
            val lexer = Highlighter()
            var state = 0
            Array(pieces.size) { i -> lexer.highlight(language, pieces[i].text, state, i == pieces.lastIndex)?.also { state = it.state } }
        }
    }
    LaunchedEffect(text) { if (line > 1) list.scrollToItem((line - 1) / PIECE) }
    val scroll = remember(text) { Sideways() }
    val digits = (pieces.size * PIECE).toString().length
    val gutter = with(LocalDensity.current) { (Type.codeS.fontSize.toDp() * 0.55f * digits) + 22.dp }
    val marked = if (picks != null) picks.range ?: IntRange.EMPTY else line..line
    val lines: @Composable (Modifier) -> Unit = { m ->
        LazyColumn(m.then(Modifier.fillMaxSize().then(if (wrap) Modifier else Modifier.scrollable(scroll.state, Orientation.Horizontal))), list, PaddingValues(top = 8.dp, bottom = 24.dp)) {
            items(pieces.size, { it }) { i -> PieceRow(theme, pieces[i], colours.getOrNull(i), wrap, marked, scroll, gutter, picks) }
        }
    }
    if (picks == null) SelectionContainer(modifier) { lines(Modifier) } else lines(modifier)
}

@Composable
private fun PieceRow(theme: Theme, piece: Piece, colours: Highlight?, wrap: Boolean, marked: IntRange, scroll: Sideways, gutter: androidx.compose.ui.unit.Dp, picks: LinePicks?) {
    val ink = remember(theme) { Type.codeS.copy(color = theme.text.primary) }
    val quiet = remember(theme) { Type.codeS.copy(color = theme.text.tertiary, textAlign = TextAlign.End) }
    val count = remember(piece) { piece.text.count { it == '\n' } + 1 }
    val words = remember(piece, colours, theme) { annotated(theme, piece.text, colours) }
    // Wrapped, a line is as high as its words: then each has a row of its own.
    if (wrap) {
        androidx.compose.foundation.layout.Column(Modifier.fillMaxWidth()) {
            var at = 0
            for (n in 0 until count) {
                val end = piece.text.indexOf('\n', at).let { if (it < 0) piece.text.length else it }
                val from = at
                Row(Modifier.fillMaxWidth().mark(theme, piece.first + n in marked).then(if (picks == null) Modifier else Modifier.pointerInput(picks, piece) { detectTapGestures { picks.tap(piece.first + n) } })) {
                    BasicText("${piece.first + n}", Modifier.width(gutter).padding(end = 12.dp), quiet)
                    BasicText(remember(words, from, end) { words.subSequence(from, end) }, Modifier.weight(1f).padding(end = 12.dp), ink)
                }
                at = end + 1
            }
        }
        return
    }
    val height = Type.codeS.lineHeight
    Row(
        Modifier.fillMaxWidth().drawBehind {
            val from = maxOf(marked.first, piece.first)
            val to = minOf(marked.last, piece.first + count - 1)
            if (from <= to) drawRect(theme.accent.subtle, Offset(0f, (from - piece.first) * height.toPx()), Size(size.width, (to - from + 1) * height.toPx()))
        }.then(if (picks == null) Modifier else Modifier.pointerInput(picks, piece) { detectTapGestures { at -> picks.tap(piece.first + (at.y / height.toPx()).toInt().coerceIn(0, count - 1)) } }),
    ) {
        BasicText(remember(piece) { (0 until count).joinToString("\n") { "${piece.first + it}" } }, Modifier.width(gutter).padding(end = 12.dp), quiet)
        Box(Modifier.weight(1f).clipToBounds()) {
            BasicText(
                words,
                Modifier.layout { m, c ->
                    val p = m.measure(Constraints(maxHeight = c.maxHeight))
                    scroll.room = c.maxWidth
                    if (p.width > scroll.widest) scroll.widest = p.width + 24
                    layout(c.maxWidth, p.height) { p.place(0, 0) }
                }.graphicsLayer { translationX = -scroll.x },
                ink, softWrap = false,
            )
        }
    }
}

private fun Modifier.mark(theme: Theme, on: Boolean) = if (!on) this else drawBehind { drawRect(theme.accent.subtle) }

private fun annotated(theme: Theme, text: String, h: Highlight?): AnnotatedString {
    if (h == null) return AnnotatedString(text)
    return buildAnnotatedString {
        append(text)
        for (line in 0 until h.lineCount) {
            val last = if (line + 1 < h.lineCount) h.firstRun(line + 1) else return@buildAnnotatedString rest(theme, h, line, text.length)
            for (run in h.firstRun(line) until last) paint(theme, h, line, run, text.length)
        }
    }
}

/** The runs of the last line have no line after them to end at. */
private fun AnnotatedString.Builder.rest(theme: Theme, h: Highlight, line: Int, length: Int) {
    var run = h.firstRun(line)
    while (true) {
        val end = runCatching { h.end(run) }.getOrNull() ?: return
        paint(theme, h, line, run, length)
        if (end >= length) return
        run++
    }
}

private fun AnnotatedString.Builder.paint(theme: Theme, h: Highlight, line: Int, run: Int, length: Int) {
    val ink = inkOf(theme, h.kind(run)) ?: return
    val from = h.start(line, run)
    val to = minOf(h.end(run), length)
    if (from < to) addStyle(SpanStyle(color = ink), from, to)
}

private fun inkOf(theme: Theme, kind: Int): Color? = Inks.of(kind, theme.dark).let { if (it == 0) null else Color(it) }

private const val MOST_COLOURED = 400_000
