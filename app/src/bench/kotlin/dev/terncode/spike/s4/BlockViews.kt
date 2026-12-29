package dev.terncode.spike.s4

import android.util.SparseArray
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp

/** Horizontal position of one fence, shared by its chunks and read only while drawing. */
@Stable
internal class HScroll(private val viewport: Int) {
    var max = 0f
    var x by mutableFloatStateOf(0f)
        private set
    val state = ScrollableState { delta ->
        val to = (x + delta).coerceIn(0f, max)
        (to - x).also { x = to }
    }

    fun grow(content: Float) {
        max = maxOf(max, content - viewport)
    }
}

/** Everything a block needs to draw itself. The two modes pick the variant. */
@Stable
internal class RenderEnv(
    val palette: Palette,
    val dims: Dims,
    val styles: ComposeStyles,
    val factory: LayoutFactory,
    val code: Mode,
    val prose: Mode,
) {
    /** Layouts that were not ready and had to be built on the main thread. */
    var syncBuilds = 0
    /** Blocks whose recorded commands were missing, so the main thread issued them. */
    var unrecorded = 0
    private val hscrolls = SparseArray<HScroll>()

    fun mode(b: Block) = if (b is CodeBlock) code else prose

    fun usesBox(b: Block) = mode(b) != Mode.COMPOSE

    fun box(b: Block): TextBox? = b.box ?: factory.box(b)?.also {
        b.box = it
        syncBuilds++
    }

    /** Off the main thread, ahead of use: the one representation this variant will draw. */
    fun prepare(b: Block) {
        if (!usesBox(b)) {
            styles.prepare(b)
            return
        }
        val box = b.box ?: factory.box(b)
        if (mode(b) == Mode.RECORDED) box?.record()
        b.box = box
    }

    /** Draws a block's box; the one place that notices a missing recording. */
    fun draw(scope: DrawScope, b: Block, dx: Float, dy: Float) {
        val box = box(b) ?: return
        if (!box.draw(scope.drawContext.canvas.nativeCanvas, dx, dy) && mode(b) == Mode.RECORDED) unrecorded++
    }

    fun hscroll(b: CodeBlock): HScroll {
        val s = hscrolls[b.group] ?: HScroll(dims.textWidth).also { hscrolls.put(b.group, it) }
        s.grow(b.cols * factory.advance + 2 * dims.codePad)
        return s
    }
}

@Composable
internal fun BlockView(env: RenderEnv, block: Block) {
    if (block is ImageBlock) {
        ImageBox(block)
    } else if (env.usesBox(block)) {
        DrawnBlock(env, block) { block }
    } else {
        when (block) {
            is TextBlock -> ComposeText(env, block)
            is CodeBlock -> ComposeCode(env, block)
            is TableBlock -> ComposeTable(env, block)
            is UserBlock -> UserCard(env, block)
            is WorkBlock -> WorkRow(env, block)
            is ImageBlock -> Unit
        }
    }
}

/**
 * Every block that is not Compose text: one node, height known, read only while measuring and drawing. [now] may
 * change while the item stays composed (the streaming tail); [initial] only picks what never changes.
 */
@Composable
internal fun DrawnBlock(env: RenderEnv, initial: Block, now: () -> Block?) {
    val scroll = if (initial is CodeBlock) remember(initial) { env.hscroll(initial) } else null
    var m = Modifier.layout { measurable, c ->
        val h = now()?.let { env.heightOf(it) } ?: 0
        val p = measurable.measure(Constraints.fixed(c.maxWidth, h))
        layout(p.width, p.height) { p.place(0, 0) }
    }
    if (scroll != null) m = m.scrollable(scroll.state, Orientation.Horizontal, reverseDirection = true)
    Spacer(
        m.semantics { text = AnnotatedString(now()?.spoken().orEmpty()) }.drawBehind {
            when (val b = now()) {
                is CodeBlock -> drawCode(env, b, scroll)
                is TextBlock, is TableBlock -> env.draw(this, b, env.dims.gutter.toFloat(), env.dims.gap.toFloat())
                is UserBlock -> {
                    card(env)
                    env.draw(this, b, (env.dims.gutter + env.dims.card).toFloat(), (env.dims.gap + env.dims.card).toFloat())
                }
                is WorkBlock -> {
                    val y = (env.dims.work - (env.box(b)?.height ?: 0)) / 2f
                    env.draw(this, b, env.dims.gutter.toFloat(), y)
                }
                is ImageBlock, null -> Unit
            }
        },
    )
}

/** What a screen reader says; only asked for when one is running. */
private fun Block.spoken(): String = when (this) {
    is TextBlock -> rich.text
    is CodeBlock -> code.text
    is TableBlock -> rows.joinToString("\n") { row -> row.joinToString(", ") { it.text } }
    is UserBlock -> rich.text
    is WorkBlock -> rich.text
    is ImageBlock -> ""
}

private fun RenderEnv.heightOf(b: Block): Int = when (b) {
    is CodeBlock -> b.lines * dims.codeLine + (if (b.first) dims.codePad else 0) + (if (b.last) dims.codePad else 0)
    is WorkBlock -> dims.work
    is UserBlock -> (box(b)?.height ?: 0) + 2 * (dims.gap + dims.card)
    else -> (box(b)?.height ?: 0) + 2 * dims.gap
}

private fun DrawScope.drawCode(env: RenderEnv, block: CodeBlock, scroll: HScroll?) {
    val d = env.dims
    scroll?.grow(block.cols * env.factory.advance + 2 * d.codePad)
    codeBackground(env, block)
    val c = drawContext.canvas.nativeCanvas
    val save = c.save()
    c.clipRect(d.gutter, 0, d.gutter + d.textWidth, size.height.toInt())
    env.draw(this, block, d.gutter - (scroll?.x ?: 0f), if (block.first) d.codePad.toFloat() else 0f)
    c.restoreToCount(save)
}

@Composable
private fun ComposeText(env: RenderEnv, block: TextBlock) {
    val style = env.styles.style(block.role)
    val text = env.styles.annotate(block.rich)
    if (block.marker == null) {
        BasicText(text, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), style)
    } else {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
            BasicText(block.marker, Modifier.width(22.dp), style)
            BasicText(text, Modifier.weight(1f), style)
        }
    }
}

@Composable
private fun ComposeTable(env: RenderEnv, block: TableBlock) {
    val style = env.styles.style(Role.CELL)
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        for (row in block.rows) {
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                for (cell in row) BasicText(env.styles.annotate(cell), Modifier.weight(1f).padding(end = 6.dp), style)
            }
        }
    }
}

/** Same background and diff stripes in both code variants. */
private fun DrawScope.codeBackground(env: RenderEnv, block: CodeBlock) {
    val d = env.dims
    val left = d.gutter.toFloat()
    val size = Size(d.textWidth.toFloat(), size.height)
    val inset = Color(env.palette.bgInset)
    if (block.first || block.last) {
        // Rounded at the ends only: the middle of a long fence is one plain rectangle per chunk.
        val r = CornerRadius(d.small, d.small)
        val top = if (block.first) 0f else -d.small
        val bottom = if (block.last) size.height else size.height + d.small
        drawContext.canvas.save()
        drawContext.canvas.clipRect(0f, 0f, this.size.width, size.height)
        drawRoundRect(inset, Offset(left, top), Size(size.width, bottom - top), r)
        drawContext.canvas.restore()
    } else {
        drawRect(inset, Offset(left, 0f), size)
    }
    val marks = block.marks ?: return
    val y0 = if (block.first) d.codePad else 0
    var i = 0
    while (i < marks.size) {
        var j = i + 1
        while (j < marks.size && marks[j] == marks[i]) j++
        if (marks[i] != 0.toByte()) {
            val color = Color(if (marks[i] == 1.toByte()) env.palette.addBg else env.palette.delBg)
            val y = (y0 + i * d.codeLine).toFloat()
            drawRect(color, Offset(left, y), Size(size.width, ((j - i) * d.codeLine).toFloat()))
        }
        i = j
    }
}

@Composable
private fun ComposeCode(env: RenderEnv, block: CodeBlock) {
    val d = env.dims
    val h = remember(block) { env.hscroll(block) }
    val top = if (block.first) 12.dp else 0.dp
    val bottom = if (block.last) 12.dp else 0.dp
    Box(
        Modifier.fillMaxWidth()
            .scrollable(h.state, Orientation.Horizontal, reverseDirection = true)
            .drawBehind { codeBackground(env, block) }
            .padding(horizontal = 16.dp)
            .drawWithContent {
                clipRect { translate(left = d.codePad - h.x) { this@drawWithContent.drawContent() } }
            }
            .padding(top = top, bottom = bottom),
    ) {
        BasicText(
            env.styles.annotate(block.code),
            Modifier,
            env.styles.style(Role.CODE),
            overflow = TextOverflow.Visible,
            softWrap = false,
        )
    }
}

private fun DrawScope.card(env: RenderEnv) {
    val d = env.dims
    val at = Offset(d.gutter.toFloat(), d.gap.toFloat())
    val s = Size(d.textWidth.toFloat(), size.height - 2 * d.gap)
    val r = CornerRadius(d.radius, d.radius)
    drawRoundRect(Color(env.palette.bgRaised), at, s, r)
    drawRoundRect(Color(env.palette.strokeSubtle), at, s, r, Stroke(1f))
}

@Composable
private fun UserCard(env: RenderEnv, block: UserBlock) {
    BasicText(
        env.styles.annotate(block.rich),
        Modifier.fillMaxWidth().drawBehind { card(env) }.padding(horizontal = 30.dp, vertical = 20.dp),
        env.styles.style(Role.BODY),
    )
}

@Composable
private fun WorkRow(env: RenderEnv, block: WorkBlock) {
    BasicText(
        env.styles.annotate(block.rich),
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 11.dp),
        env.styles.style(Role.LABEL),
    )
}

@Composable
private fun ImageBox(block: ImageBlock) {
    val h = block.heightDp.dp
    Spacer(
        Modifier.fillMaxWidth().layout { m, c ->
            val p = m.measure(Constraints.fixed(c.maxWidth, h.roundToPx()))
            layout(p.width, p.height) { p.place(0, 0) }
        }.drawBehind {
            val g = 16.dp.toPx()
            val v = 6.dp.toPx()
            drawRoundRect(
                Color(block.color), Offset(g, v), Size(size.width - 2 * g, size.height - 2 * v), CornerRadius(12.dp.toPx()),
            )
        },
    )
}
