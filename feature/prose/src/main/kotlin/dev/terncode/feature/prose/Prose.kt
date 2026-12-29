package dev.terncode.feature.prose

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.tokens.Fonts
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.markdown.Block
import dev.terncode.markdown.CodeChunk
import dev.terncode.markdown.Heading
import dev.terncode.markdown.HtmlText
import dev.terncode.markdown.ImageBlock
import dev.terncode.markdown.LevelKind
import dev.terncode.markdown.Markdown
import dev.terncode.markdown.MarkdownOptions
import dev.terncode.markdown.Paragraph
import dev.terncode.markdown.RichText
import dev.terncode.markdown.Rule
import dev.terncode.markdown.Style
import dev.terncode.markdown.TableChunk
import dev.terncode.markdown.Target
import dev.terncode.markdown.highlight.Highlight
import dev.terncode.markdown.highlight.Highlighter
import dev.terncode.markdown.highlight.Language
import dev.terncode.markdown.highlight.Inks

/** Markdown that was read: for a screen that shows many of them, made off the main thread. */
@Immutable
class ProseText internal constructor(internal val blocks: List<Block>, internal val colours: List<Highlight?> = emptyList()) {
    val isEmpty: Boolean get() = blocks.isEmpty()

    companion object {
        private val Comment = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL)
        private val lexer = Highlighter(1 shl 18)

        /** What is written for the host's eyes only is not shown. Code is coloured as in messages, by the same lexers. */
        fun of(markdown: String): ProseText {
            val all = Markdown.parse(Comment.replace(markdown, "").trim(), MarkdownOptions(math = false, softBreaks = true))
            val blocks = List(all.size) { all[it] }
            var state = 0
            val colours = blocks.map { b ->
                val language = (b as? CodeChunk)?.takeIf { it.text.length <= MOST_COLOURED }?.let { Language.of(it.fence.language) }
                if (b is CodeChunk && b.part.first) state = 0
                language?.let { lexer.highlight(it, b as CodeChunk, state).also { h -> state = h.state } }
            }
            return ProseText(blocks, colours)
        }

        private const val MOST_COLOURED = 100_000
    }
}

/**
 * A text of a pull request, an issue or a file: not streamed, not endless. The thread has an engine of its own. [onTask]: a tap
 * on the [n]th task box of the text (from 0), and whether it is to be ticked; null, the boxes are only drawn.
 */
@Composable
fun Prose(
    theme: Theme, text: ProseText, modifier: Modifier = Modifier, style: TextStyle = Type.bodyM, pictures: ProsePictures? = null,
    onTask: ((n: Int, tick: Boolean) -> Unit)? = null, onLink: (String) -> Unit,
) {
    val ink = remember(theme, style) { style.copy(color = theme.text.primary) }
    val gallery = remember(text, pictures) { { galleryOf(text, pictures) } }
    val shapes = remember(text) { TableShape.of(text.blocks) }
    val tasks = remember(text, onTask != null) { if (onTask == null) emptyMap() else taskBoxes(text) }
    SelectionContainer(modifier) {
        CompositionLocalProvider(LocalProseGallery provides gallery) {
            Column(Modifier.fillMaxWidth()) {
                text.blocks.forEachIndexed { i, b ->
                    val tick = onTask?.let { t -> { level: Int -> tasks[i.toLong() shl 8 or level.toLong()]?.let { n -> t(n, b.frame.kind(level) == LevelKind.TASK_OPEN) } ?: Unit } }
                    Framed(theme, b, i, ink, onLink, text.colours, pictures, shapes[i], tick)
                }
            }
        }
    }
}

/** How many task boxes it draws. */
val ProseText.taskBoxCount: Int get() = taskBoxes(this).size

/** Each task box that is drawn, by block and level, to its number in the text. */
private fun taskBoxes(text: ProseText): Map<Long, Int> {
    val all = HashMap<Long, Int>()
    text.blocks.forEachIndexed { i, b ->
        for (level in 0 until b.frame.depth) {
            val kind = b.frame.kind(level)
            if (b.frame.opens(level) && (kind == LevelKind.TASK_OPEN || kind == LevelKind.TASK_DONE)) all[i.toLong() shl 8 or level.toLong()] = all.size
        }
    }
    return all
}

@Composable
fun Prose(theme: Theme, markdown: String, modifier: Modifier = Modifier, style: TextStyle = Type.bodyM, pictures: ProsePictures? = null, onLink: (String) -> Unit) =
    Prose(theme, remember(markdown) { ProseText.of(markdown) }, modifier, style, pictures, onLink = onLink)

@Composable
private fun Framed(theme: Theme, b: Block, i: Int, ink: TextStyle, onLink: (String) -> Unit, colours: List<Highlight?>, pictures: ProsePictures?, shape: TableShape?, tick: ((level: Int) -> Unit)? = null) {
    // The pieces of a long table stand together.
    val top = if (i == 0 || b is TableChunk && !b.part.first) 0.dp else if (b.frame.depth > 0 && !b.gap) 3.dp else 10.dp
    if (b.frame.depth == 0) return Content(theme, b, ink, onLink, Modifier.padding(top = top), colours.getOrNull(i), pictures, shape)
    Row(Modifier.fillMaxWidth().padding(top = top).height(IntrinsicSize.Min)) {
        for (level in 0 until b.frame.depth) Marker(theme, b, level, ink, tick)
        Content(theme, b, ink, onLink, Modifier.weight(1f), colours.getOrNull(i), pictures, shape)
    }
}

@Composable
private fun Marker(theme: Theme, b: Block, level: Int, ink: TextStyle, tick: ((level: Int) -> Unit)? = null) {
    val f = b.frame
    if (f.kind(level) == LevelKind.QUOTE) {
        val line = theme.stroke.strong
        Spacer(Modifier.width(14.dp).fillMaxHeight().drawBehind { drawRect(line, size = size.copy(width = 3.dp.toPx())) })
        return
    }
    val words = when {
        !f.opens(level) -> ""
        f.kind(level) == LevelKind.ORDERED -> "${f.number(level)}."
        f.kind(level) == LevelKind.BULLET -> "•"
        f.kind(level) == LevelKind.TASK_DONE -> "☑"
        else -> "☐"
    }
    val box = tick != null && (words == "☐" || words == "☑")
    val press = if (!box) Modifier else Modifier.toggleable(words == "☑", role = Role.Checkbox) { tick(level) }
    Text(words, ink, theme.text.secondary, press.widthIn(min = 20.dp).padding(end = 6.dp))
}

@Composable
private fun Content(theme: Theme, b: Block, ink: TextStyle, onLink: (String) -> Unit, modifier: Modifier, colours: Highlight?, pictures: ProsePictures?, shape: TableShape?) {
    when (b) {
        is Paragraph -> BasicText(remember(theme, b, onLink) { annotated(theme, b.text, onLink) }, modifier, ink)
        is Heading -> {
            val style = remember(theme, b.level) { (if (b.level <= 1) Type.titleL else if (b.level == 2) Type.titleM else Type.labelL).copy(color = theme.text.primary, fontWeight = FontWeight.W600) }
            BasicText(remember(theme, b, onLink) { annotated(theme, b.text, onLink) }, modifier.padding(top = 4.dp).semantics { heading() }, style)
        }
        is CodeChunk -> Code(theme, b, colours, modifier)
        is TableChunk -> Table(theme, b, shape, remember(theme, onLink) { { text: RichText -> annotated(theme, text, onLink) } }, modifier)
        is ImageBlock -> {
            val picture = remember(b, pictures) { pictures?.of(b.target.href) }
            if (pictures != null && picture != null) PictureBlock(theme, pictures, picture, b, onLink, modifier)
            else BasicText(remember(theme, b, onLink) { link(theme, b.alt.ifEmpty { "Picture" }, b.target, onLink) }, modifier, ink)
        }
        is HtmlText -> Text(b.text.trim(), Type.codeS, theme.text.tertiary, modifier)
        is Rule -> {
            val line = theme.stroke.subtle
            Spacer(modifier.fillMaxWidth().height(17.dp).drawBehind { drawRect(line, topLeft = androidx.compose.ui.geometry.Offset(0f, size.height / 2), size = size.copy(height = 1.dp.toPx())) })
        }
    }
}

/** The chunks of one block stand together without a seam. */
@Composable
private fun Code(theme: Theme, b: CodeChunk, colours: Highlight?, modifier: Modifier) {
    val shape = if (b.part.first && b.part.last) Radius.input else 4.dp
    Row(modifier.fillMaxWidth().surface(theme.bg.inset, theme.stroke.subtle, shape).horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 9.dp)) {
        BasicText(remember(theme, b, colours) { coloured(theme, b.text, colours) }, style = remember(theme) { Type.codeS.copy(color = theme.text.primary) }, softWrap = false)
    }
}

private fun coloured(theme: Theme, text: String, h: Highlight?): AnnotatedString = buildAnnotatedString {
    append(text)
    if (h == null) return@buildAnnotatedString
    for (line in 0 until h.lineCount) {
        for (run in h.firstRun(line) until h.firstRun(line + 1)) {
            val ink = inkOf(theme, h.kind(run)) ?: continue
            val from = h.start(line, run)
            val to = minOf(h.end(run), text.length)
            if (from < to) addStyle(SpanStyle(color = ink), from, to)
        }
    }
}

/** The colours of code in messages and files. */
private fun inkOf(theme: Theme, kind: Int): Color? = Inks.of(kind, theme.dark).let { if (it == 0) null else Color(it) }

private val Inline = 0.94.em

private fun annotated(theme: Theme, t: RichText, onLink: (String) -> Unit): AnnotatedString = buildAnnotatedString {
    append(t.text)
    for (i in 0 until t.runCount) {
        val style = t.style(i)
        val from = t.start(i)
        val to = t.end(i)
        if (style and Style.STRONG != 0) addStyle(SpanStyle(fontWeight = FontWeight.W600), from, to)
        if (style and Style.EMPHASIS != 0) addStyle(SpanStyle(fontStyle = FontStyle.Italic), from, to)
        if (style and Style.STRIKE != 0) addStyle(SpanStyle(textDecoration = TextDecoration.LineThrough), from, to)
        if (style and Style.CODE != 0) addStyle(SpanStyle(fontFamily = Fonts.code, fontSize = Inline, background = theme.bg.inset, fontFeatureSettings = Type.CODE_FEATURES), from, to)
        if (style and Style.HTML != 0) addStyle(SpanStyle(color = theme.text.tertiary), from, to)
        val target = t.target(i)
        if (target != null && from < to) addLink(clickable(theme, target, onLink), from, to)
    }
}

private fun link(theme: Theme, words: String, target: Target, onLink: (String) -> Unit): AnnotatedString = buildAnnotatedString {
    append(words)
    addLink(clickable(theme, target, onLink), 0, words.length)
}

private fun clickable(theme: Theme, target: Target, onLink: (String) -> Unit): LinkAnnotation.Clickable {
    val href = target.link?.href ?: target.href
    return LinkAnnotation.Clickable(href, TextLinkStyles(SpanStyle(color = theme.accent.text))) { onLink(href) }
}
