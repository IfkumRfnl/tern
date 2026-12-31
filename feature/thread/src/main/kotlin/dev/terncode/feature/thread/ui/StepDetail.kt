package dev.terncode.feature.thread.ui

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Text
import dev.terncode.design.components.divider
import dev.terncode.design.components.drawSurface
import dev.terncode.design.components.surface
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Fonts
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.design.tokens.hairline
import dev.terncode.feature.thread.ThreadModel
import dev.terncode.feature.thread.model.CodeWrap
import dev.terncode.feature.thread.model.DetailBlock
import dev.terncode.feature.thread.model.Step
import dev.terncode.feature.thread.model.ThreadReads
import dev.terncode.design.components.Button
import dev.terncode.design.tokens.edge
import dev.terncode.design.tokens.well
import dev.terncode.feature.thread.model.contentOf
import dev.terncode.feature.thread.model.diffLines
import dev.terncode.feature.thread.text.DiffPlate
import dev.terncode.feature.thread.text.LineMaker
import dev.terncode.feature.thread.text.Look
import dev.terncode.feature.thread.text.Recorded
import dev.terncode.feature.thread.text.TextThread
import dev.terncode.feature.thread.view.AttachmentMark
import dev.terncode.feature.thread.view.StepContent
import dev.terncode.feature.thread.view.ViewedPicture
import dev.terncode.feature.thread.model.CommandLabel
import dev.terncode.protocol.model.CommandExecutionItem
import dev.terncode.protocol.model.DynamicToolItem
import dev.terncode.protocol.model.ReasoningItem
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.text.style.TextOverflow
import dev.terncode.protocol.model.ViewedImages
import kotlin.math.max

/** `.sd`: what is behind an open step. Asked for when it is opened, and not again while it is. */
@Composable
internal fun StepDetail(theme: Theme, model: ThreadModel, cell: BlockCell, actions: ItemActions) {
    val step = (cell.block as? DetailBlock)?.step ?: return
    val look = model.renderer.look ?: return
    val state = remember(step.id) { DetailState(contentOf(step), look) }
    DisposableEffect(step.id) {
        val handle = if (state.isWhole) null else model.source.detail(step.id, state::told)
        onDispose { handle?.close() }
    }
    val last by remember(cell) { derivedStateOf { cell.block.card.last } }
    Box(
        Modifier.fillMaxWidth()
            .drawBehind {
                val end = if (last) size.height - 24.dp.toPx() else size.height
                drawRect(theme.stroke.subtle, Offset(look.gutter + 9.5.dp.toPx(), 0f), Size(hairline(), end))
            }
            .padding(start = 46.dp, end = 16.dp, bottom = if (last) 8.dp + LineMaker.GROUP_END.dp else 8.dp),
    ) {
        Column {
            viewedPicture(step)?.let { mark ->
                Box(Modifier.padding(bottom = 6.dp)) { Attachment(theme, model.source.pictures, mark, model.workspace) { actions.openFile(mark, listOf(mark)) } }
            }
            ToolPictures(theme, model, (state.content as? StepContent.Output)?.pictures.orEmpty(), actions)
            // T3 ThreadReadWorkLogLink: the thread a call read opens from its step.
            ThreadReads.of(step.item)?.let { read ->
                val title = read.title ?: "thread"
                Button(theme, "Open thread $title", Modifier.padding(bottom = 6.dp), small = true) { actions.openThread(read.href, title) }
            }
            CommandWords(theme, step, actions)
            Content(theme, look, state) { actions.openPatch(step.label, it) }
            (state.content as? StepContent.Output)?.log?.let { path ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Output truncated", Type.labelM, theme.text.tertiary, Modifier.padding(end = 4.dp))
                    if (path.isNotEmpty()) Button(theme, "Copy log path", small = true) { actions.copyText(path) }
                }
            }
            // T3: each thought of an open group is copied by itself.
            (step.item as? ReasoningItem)?.text?.trim()?.takeIf { it.isNotEmpty() }?.let { t -> CopyButton(theme, "Copy thought") { actions.copyText(t) } }
        }
    }
}

/** What a command prints while it runs, wherever it is shown; nothing until it says something. */
@Composable
internal fun LiveOutput(theme: Theme, model: ThreadModel, itemId: String) {
    val look = model.renderer.look ?: return
    val state = remember(itemId) { DetailState(null, look) }
    DisposableEffect(itemId) {
        val handle = model.source.detail(itemId, state::told)
        onDispose { handle.close() }
    }
    if ((state.content as? StepContent.Output)?.text?.isNotEmpty() == true) Output(theme, look, state)
}

/** The whole of a command, apart from what it printed: its line in the group has room for the beginning, or says what it is for. */
@Composable
private fun CommandWords(theme: Theme, step: Step, actions: ItemActions) {
    val input = (step.item as? CommandExecutionItem)?.input ?: return
    val command = remember(input) { CommandLabel.display(input).trim() }
    if (command.isEmpty()) return
    val ink = theme.text.primary
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        BasicText(if (command.length > COMMAND) command.take(COMMAND) + "…" else command, Modifier.weight(1f).padding(top = 13.dp, bottom = 8.dp), Type.codeS, color = ColorProducer { ink }, maxLines = 12, overflow = TextOverflow.Ellipsis)
        CopyButton(theme, "Copy command") { actions.copyText(command) }
    }
}

private const val COMMAND = 4_000

/** The picture of the workspace a tool opened, from its path (T3 `workEntryViewedImagePath`). */
internal fun viewedPicture(step: Step): AttachmentMark? {
    val item = step.item as? DynamicToolItem ?: return null
    return ViewedImages.of(item)?.let { ViewedPicture.mark(item.threadId, it) }
}

@Composable
private fun Content(theme: Theme, look: Look, state: DetailState, openPatch: (String) -> Unit) {
    when (val c = state.content) {
        null -> Unit
        StepContent.Waiting -> Words(theme, StepContent.Words("Waiting for output"))
        is StepContent.Output -> if (c.text.isNotEmpty() || c.pictures.isEmpty()) Output(theme, look, state)
        is StepContent.Patch -> Patch(theme, look, state) { openPatch(c.diff) }
        is StepContent.Words -> Words(theme, c)
        is StepContent.Failed -> Words(theme, StepContent.Words(c.message))
    }
}

/** What an open step shows, as it comes in. */
@Stable
private class DetailState(known: StepContent?, private val look: Look) {
    /** The thread itself has all of it. */
    val isWhole = known != null

    /** Null for the moment it takes to shape what is known already. */
    var content: StepContent? by mutableStateOf(if (isWhole) known as? StepContent.Words else StepContent.Waiting)
        private set
    var lines: List<String> by mutableStateOf(emptyList(), referentialEqualityPolicy())
        private set
    var patch: Recorded? by mutableStateOf(null)
        private set

    init {
        if (known != null && known !is StepContent.Words) TextThread.run { take(known) }
    }

    /** Any thread. */
    fun told(now: StepContent) {
        TextThread.run { take(now) }
    }

    private fun take(now: StepContent) {
        val split = (now as? StepContent.Output)?.let { CodeWrap.withoutTabs(it.text).trimEnd('\n').split('\n') }
        val drawn = (now as? StepContent.Patch)?.let { p -> DiffPlate.of(look, diffLines(p.diff), look.width - look.px(64f)).also { it.record() } }
        if (split != null) lines = split
        if (drawn != null) patch = drawn
        content = now
    }
}

@Composable
private fun Words(theme: Theme, words: StepContent.Words) {
    val text = remember(words) {
        buildAnnotatedString {
            append(words.text)
            if (words.code.isNotEmpty()) withStyle(SpanStyle(fontFamily = Fonts.code, fontSize = Type.codeInline)) { append(words.code) }
            append(words.after)
        }
    }
    val ink = theme.text.secondary
    BasicText(text, Modifier.padding(top = 2.dp, bottom = 4.dp), Type.labelM, color = ColorProducer { ink })
}

/** `.out`: at most 232 dp, with its own scrolling both ways. Only the lines that are seen are drawn. */
@Composable
private fun Output(theme: Theme, look: Look, state: DetailState) {
    val view = remember(state) { OutputView(look) { state.lines } }
    Spacer(
        Modifier.fillMaxWidth()
            .scrollable(view.vertical, Orientation.Vertical, reverseDirection = true)
            .scrollable(view.horizontal, Orientation.Horizontal, reverseDirection = true)
            .layout { m, c ->
                val height = view.measure(c.maxWidth, 232.dp.roundToPx(), 10.dp.roundToPx())
                val p = m.measure(Constraints.fixed(c.maxWidth, height))
                layout(p.width, p.height) { p.place(0, 0) }
            }
            .semantics { text = AnnotatedString(state.lines.takeLast(SPOKEN).joinToString("\n")) }
            .drawBehind {
                drawSurface(theme.well, theme.edge, Radius.input.toPx())
                view.draw(this)
            },
    )
}

private const val SPOKEN = 40

/** Where an output is scrolled to. It keeps to its end while it grows, until the user moves it away. */
@Stable
private class OutputView(private val look: Look, private val lines: () -> List<String>) {
    private var x by mutableFloatStateOf(0f)

    /** Distance from the end: what is added to the end moves nothing that is looked at, and an end stays an end. */
    private var up by mutableFloatStateOf(0f)
    private var rangeX = 0f
    private var rangeY = 0f
    private var pad = 0

    val vertical = ScrollableState { delta ->
        val to = (up - delta).coerceIn(0f, rangeY)
        (up - to).also { up = to }
    }
    val horizontal = ScrollableState { delta ->
        val to = (x + delta).coerceIn(0f, rangeX)
        (to - x).also { x = to }
    }

    fun measure(width: Int, most: Int, pad: Int): Int {
        this.pad = pad
        val all = lines()
        val whole = all.size * look.output.line + 2 * pad
        val height = minOf(whole, most)
        rangeY = (whole - height).toFloat()
        // The longest line is found by its length: cells are of one width.
        rangeX = max(0f, all.maxOf { it.length } * look.output.advance + 2 * pad + look.px(2f) - width)
        return height
    }

    fun draw(scope: DrawScope) = with(scope) {
        val all = lines()
        val step = look.output.line
        val top = pad - (rangeY - up.coerceAtMost(rangeY))
        val first = ((-top) / step).toInt().coerceIn(0, all.size)
        val last = ((size.height - top) / step).toInt().coerceIn(-1, all.size - 1)
        val edge = hairline()
        clipRect(edge, edge, size.width - edge, size.height - edge) {
            val c = drawContext.canvas.nativeCanvas
            val cell = look.output.advance
            for (i in first..last) {
                val line = all[i]
                if (line.isBlank()) continue
                // Of a very long line (JSON, a bundle) only the part that is seen.
                var from = if (line.length <= LONGEST) 0 else ((x - pad) / cell).toInt().coerceIn(0, line.length)
                if (from in 1..<line.length && line[from].isLowSurrogate()) from--
                val to = if (line.length <= LONGEST) line.length else minOf(line.length, from + (size.width / cell).toInt() + 3)
                if (to > from) c.drawText(line, from, to, pad + edge - x + from * cell, top + i * step + look.output.baseline, look.output.paint)
            }
        }
    }

    private companion object {
        const val LONGEST = 2000
    }
}

/** An edit: the same lines as a diff in prose, without its head. */
@Composable
private fun Patch(theme: Theme, look: Look, state: DetailState, open: () -> Unit) {
    val plate = state.patch ?: return
    val scroll = remember(state) { HScroll() }
    val limit = look.px(PATCH_MOST)
    val clipped = plate.height + look.px(12f) > limit
    Column(Modifier.fillMaxWidth().surface(theme.well, theme.edge, Radius.input)) {
        PatchBody(plate, scroll, limit)
        if (clipped) Box(Modifier.fillMaxWidth().tap(theme, MorePress, onClick = open).height(48.dp).divider(theme, 0.dp), Alignment.Center) {
            Text("Show all ${plate.height / look.diffText.line} lines", Type.labelL, theme.text.secondary, maxLines = 1)
        }
    }
}

private val MorePress = PressLook(radius = 11.dp)

@Composable
private fun PatchBody(plate: Recorded, scroll: HScroll, limit: Int) {
    Spacer(
        Modifier.fillMaxWidth()
            .scrollable(scroll.state, Orientation.Horizontal, reverseDirection = true)
            .layout { m, c ->
                val p = m.measure(Constraints.fixed(c.maxWidth, minOf(limit, plate.height + 12.dp.roundToPx() + 2)))
                scroll.reach = (plate.width - c.maxWidth).toFloat()
                layout(p.width, p.height) { p.place(0, 0) }
            }
            .drawBehind {
                val edge = hairline()
                clipRect(edge, edge, size.width - edge, size.height - edge) {
                    plate.draw(drawContext.canvas.nativeCanvas, edge - scroll.x, 6.dp.toPx() + edge)
                }
            },
    )
}

/** A longer edit is clipped, and whole in the viewer. */
private const val PATCH_MOST = 320f
