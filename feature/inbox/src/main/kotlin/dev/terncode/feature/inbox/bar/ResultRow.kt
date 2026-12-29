package dev.terncode.feature.inbox.bar

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.SemanticsModifierNode
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.invalidateSemantics
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import dev.terncode.design.icons.Icons
import dev.terncode.design.icons.drawIcon
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.AvatarColors
import dev.terncode.feature.inbox.model.RowProject
import dev.terncode.feature.inbox.row.Ink
import dev.terncode.feature.inbox.row.RowContext
import dev.terncode.feature.inbox.row.TickListener
import dev.terncode.feature.inbox.row.Ticker
import dev.terncode.feature.inbox.row.drawAvatar
import dev.terncode.feature.inbox.row.drawDot
import dev.terncode.feature.inbox.row.tint
import dev.terncode.feature.inbox.search.ActionResult
import dev.terncode.feature.inbox.search.CommandResult
import dev.terncode.feature.inbox.search.LinkResult
import dev.terncode.feature.inbox.search.ProjectResult
import dev.terncode.feature.inbox.search.SearchResult
import dev.terncode.feature.inbox.search.ThreadResult
import kotlin.math.max

/** `.sr-row`: 56 dp, drawn as one node like the rows of the list. [best] is the one the Go key opens. */
@Composable
internal fun ResultRow(result: SearchResult, best: Boolean, ctx: RowContext, onClick: () -> Unit) {
    val inks = ctx.style.inks
    val height = with(ctx.style.density) { max(56.dp.toPx(), 16.dp.toPx() + inks.found.height + inks.detail.height).toDp() }
    Spacer(
        Modifier
            .tap(ctx.theme, onClick = onClick)
            .fillMaxWidth()
            .height(height)
            .then(ResultElement(result, best, ctx)),
    )
}

private data class ResultElement(val result: SearchResult, val best: Boolean, val ctx: RowContext) : ModifierNodeElement<ResultNode>() {
    override fun create() = ResultNode(this)

    override fun update(node: ResultNode) = node.set(this)

    override fun InspectorInfo.inspectableProperties() {
        name = "searchResult"
    }
}

private class ResultNode(private var of: ResultElement) : Modifier.Node(), DrawModifierNode, SemanticsModifierNode, TickListener {
    private var shape: ResultShape? = null
    override val shouldAutoInvalidate get() = false

    private val ctx get() = of.ctx
    private val thread get() = (of.result as? ThreadResult)?.row

    fun set(next: ResultElement) {
        val other = next.result.key != of.result.key
        of = next
        shape = null
        ctx.ticker.changed(this)
        invalidateDraw()
        if (other) invalidateSemantics()
    }

    override fun onAttach() = ctx.ticker.add(this)

    override fun onDetach() = ctx.ticker.remove(this)

    override fun nextChange(now: Long): Long = thread?.let { Ticker.nextLabel(it, now) } ?: Long.MAX_VALUE

    override fun onTick(now: Long) {
        val row = thread ?: return
        if (shape?.end?.text == ctx.style.label(row, now)) return
        shape = null
        invalidateDraw()
    }

    override fun ContentDrawScope.draw() {
        val s = shape ?: shapeResult(of.result, ctx.style, ctx.shapes.now()).also { shape = it }
        val theme = ctx.theme
        if (of.best) drawRect(theme.accent.subtle)
        lead(this)
        val quiet = if (of.best) theme.text.secondary else theme.text.tertiary
        val inks = ctx.style.inks
        val x = ctx.style.textX
        val block = inks.found.height + if (s.detail == null) 0f else inks.detail.height
        val top = (size.height - block) / 2
        line(this, s.title, x, top, inks.found to inks.foundMark, theme.text.primary)
        if (s.detail != null) line(this, s.detail, x, top + inks.found.height, inks.detail to inks.detailMark, quiet)
        val endInk = thread?.let { ctx.style.clockInk(it) } ?: inks.time
        endInk.draw(this, s.end, size.width - ctx.style.gutter - s.end.width, (size.height - endInk.height) / 2, quiet)
        drawContent()
    }

    private fun line(scope: DrawScope, text: MarkedLine, x: Float, y: Float, inks: Pair<Ink, Ink>, color: Color) {
        var at = x
        val base = y + inks.first.baseline
        for (p in text.parts) {
            at = (if (p.found) inks.second else inks.first).drawOn(scope, p.line, at, base, if (p.found) ctx.theme.accent.text else color)
        }
    }

    private fun lead(scope: DrawScope) = with(scope) {
        val x = ctx.style.gutter
        val avatar = ctx.style.avatar
        val top = (size.height - avatar) / 2
        when (val r = of.result) {
            is CommandResult -> {
                val icon = 20.dp.toPx()
                drawIcon(r.command.icon(), ctx.theme.text.secondary, Offset(x + (avatar - icon) / 2, (size.height - icon) / 2), 20.dp)
            }
            is ActionResult -> {
                val icon = 20.dp.toPx()
                drawIcon(r.action.icon, ctx.theme.text.secondary, Offset(x + (avatar - icon) / 2, (size.height - icon) / 2), 20.dp)
            }
            is ThreadResult -> avatar(r.row.project, r.row.key.environmentId, top)
            is ProjectResult -> avatar(r.project, r.project.environmentId, top)
            is LinkResult -> {
                val icon = 20.dp.toPx()
                drawIcon(Icons.Link, ctx.theme.text.secondary, Offset(x + (avatar - icon) / 2, (size.height - icon) / 2), 20.dp)
            }
        }
    }

    private fun DrawScope.avatar(project: RowProject, environment: String, top: Float) {
        val at = Offset(ctx.style.gutter, top)
        drawAvatar(this, ctx.style.inks, project, at, ctx.theme.text.primary)
        val machine = ctx.machines[environment]
        // `--under` is the screen's colour here, also on the best row.
        if (machine != null && machine.online) drawDot(this, at, ctx.style.avatar, ctx.theme.tint(machine.tint), ctx.theme.bg.base)
    }

    override fun SemanticsPropertyReceiver.applySemantics() {
        contentDescription = speakResult(of.result)
    }
}
