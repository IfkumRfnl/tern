package dev.terncode.feature.inbox.row

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.SemanticsModifierNode
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.invalidateSemantics
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import dev.terncode.design.icons.Tern
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.hairline
import dev.terncode.feature.inbox.model.Bucket
import dev.terncode.feature.inbox.model.GroupHead
import dev.terncode.feature.inbox.model.GroupOutline
import dev.terncode.feature.inbox.model.InboxRow
import dev.terncode.feature.inbox.model.MachineKind
import dev.terncode.feature.inbox.model.RowAnswer
import dev.terncode.feature.inbox.model.SwipeAct
import dev.terncode.feature.inbox.model.UnsentTask
import dev.terncode.feature.inbox.model.canSnooze
import kotlin.math.roundToInt

/** What rows report. One object for all rows, so a row is skipped when only the list around it changed. */
@Stable
internal interface RowHandler {
    fun open(row: InboxRow)
    fun menu(row: InboxRow, at: Rect)
    fun allow(row: InboxRow)
    fun deny(row: InboxRow)

    /** A tap on the row's pull request or issue badge. */
    fun badge(row: InboxRow, kind: BadgeKind)

    /** The swipe's first button, and a full swipe: Settle, Un-settle a settled row, Wake a snoozed one. */
    fun primary(row: InboxRow)

    /** The swipe's Snooze button: the times to snooze until, as a menu at [at] (in the root). */
    fun snoozeMenu(row: InboxRow, at: Rect)

    /** One of the swipe's buttons: [act] on the row; Snooze's times are a menu at [at] (in the root). */
    fun swiped(row: InboxRow, act: SwipeAct, at: Rect) = Unit

    /** An Unsent row's swipe: Delete or Discard, which asks first. */
    fun removeUnsent(task: UnsentTask, at: Rect) = Unit

    /** What became of the last answer to the row's request. */
    fun answer(row: InboxRow): RowAnswer

    /** An Unsent row: the queued thread, or the new-thread screen with the draft. */
    fun openUnsent(task: UnsentTask) = Unit

    /** An Unsent row's long press: Delete or Discard, which asks first. */
    fun unsentMenu(task: UnsentTask, at: Rect) = Unit

    /** The ⋯ or a long press on a group's heading: what can be done to the whole group (T3 web's group menu). */
    fun groupMenu(head: GroupHead, at: Rect) = Unit

    /** The heading's first swipe button, and its full swipe: every thread of the group there settles, or wakes, or comes back. */
    fun groupPrimary(head: GroupHead) = Unit

    /** The heading's Snooze button: the times to snooze the whole group until. */
    fun groupSnoozeMenu(head: GroupHead, at: Rect) = Unit
}

/** What a row needs to know about a machine. [live]: what its rows ask is what it asks now. */
internal data class Machine(val name: String, val tint: Int, val online: Boolean, val live: Boolean, val kind: MachineKind = MachineKind.Desktop) {
    val mark = MachineMark(name, kind)
}

/** How rows of a thread group are drawn: shaped narrower by [indent] pixels and drawn that far in. */
internal class GroupedRows(val painter: RowPainter, val shapes: RowShapes, val indent: Float)

/** Shared by all rows of the list. [active] is false while another screen covers the inbox. */
@Stable
internal class RowContext(
    val painter: RowPainter,
    val shapes: RowShapes,
    val ticker: Ticker,
    val handler: RowHandler,
    val machines: Map<String, Machine>,
    val active: State<Boolean>,
    /** The row whose swipe buttons stand open. */
    val open: OpenRow = OpenRow(),
    /** While the list is selecting: a tap picks the row, and nothing else happens on it. */
    val selecting: dev.terncode.feature.inbox.select.Selecting? = null,
    /** Makes [grouped], the first time a row of a thread group is drawn. */
    private val grouping: (() -> GroupedRows)? = null,
) {
    val theme: Theme get() = painter.theme
    val style: RowStyle get() = painter.style

    /** Rows in a thread group. Main thread. */
    val grouped: GroupedRows by lazy(LazyThreadSafetyMode.NONE) { grouping?.invoke() ?: GroupedRows(painter, shapes, 0f) }

    fun machineName(row: InboxRow): String? = if (machines.size < 2) null else machines[row.key.environmentId]?.name

    fun machineMark(row: InboxRow): MachineMark? = if (machines.size < 2) null else machines[row.key.environmentId]?.mark

    fun shape(row: InboxRow): RowShape = shapes.of(row, machineMark(row))

    /** The shape of a row, in its thread group when it has an [outline]. */
    fun shape(row: InboxRow, outline: GroupOutline?): RowShape = if (outline == null) shape(row) else grouped.shapes.of(row, machineMark(row), outline.diff)

    /** The height of a row, in its thread group or not. */
    fun height(row: InboxRow, outline: GroupOutline?): Int = shape(row, outline).height

    /** The badge under a finger at [x], [y] in the row; only those that open something. */
    fun badgeAt(row: InboxRow, x: Float, y: Float, outline: GroupOutline? = null): BadgeKind? {
        if (outline == null) return style.badgeAt(shape(row), x, y)
        val g = grouped
        return g.painter.style.badgeAt(shape(row, outline), x - g.indent, y)
    }
}

/**
 * A row: one node that draws everything, and the tern of a thread at work. [inset] is how far the row's own edge is from the edge of the list (rows in the
 * card); [picked] is null when the list is not selecting. No text node, no nested measuring; the height is the shape's,
 * which a ticking label never changes (the title wraps against the widest label of its status).
 */
@Composable
internal fun ThreadRowBody(row: InboxRow, ctx: RowContext, inset: Float, line: Boolean, modifier: Modifier = Modifier, picked: Boolean? = null, outline: GroupOutline? = null) {
    val element = ThreadRowElement(row, ctx, inset, line, picked, outline)
    Layout(
        content = {
            // Its own layer: a beat of the wings does not draw the row again.
            if (ctx.style.flies(row)) Tern(ctx.theme.accent.text, Modifier.graphicsLayer { }, RowStyle.TERN.dp, flying = ctx.active.value, glides = true, stroke = 1.6.dp)
        },
        modifier = modifier then element,
    ) { children, c ->
        val shape = ctx.shape(row, outline)
        val tern = children.firstOrNull()?.measure(Constraints())
        layout(c.maxWidth, shape.height) {
            val end = if (tern == null) null else shape.pieces.firstOrNull { it.kind == Piece.Kind.End }
            if (tern != null && end != null) {
                val x = end.x + end.width - tern.width - inset + if (outline == null) 0f else ctx.grouped.indent
                tern.place(x.roundToInt(), (end.y + (end.height - tern.height) / 2).roundToInt())
            }
        }
    }
}

private data class ThreadRowElement(
    val row: InboxRow,
    val ctx: RowContext,
    val inset: Float,
    val line: Boolean,
    val picked: Boolean?,
    val outline: GroupOutline?,
) : ModifierNodeElement<ThreadRowNode>() {
    override fun create() = ThreadRowNode(this)

    override fun update(node: ThreadRowNode) = node.set(this)

    override fun InspectorInfo.inspectableProperties() {
        name = "threadRow"
    }
}

private class ThreadRowNode(private var of: ThreadRowElement) :
    Modifier.Node(), DrawModifierNode, SemanticsModifierNode, TickListener {
    private var shape: RowShape? = null
    override val shouldAutoInvalidate get() = false

    private val row get() = of.row
    private val ctx get() = of.ctx

    fun set(next: ThreadRowElement) {
        if (isAttached && ctx.ticker !== next.ctx.ticker) {
            ctx.ticker.remove(this)
            next.ctx.ticker.add(this)
        }
        val content = row !== next.row || of.picked != next.picked || of.outline != next.outline
        val restyled = ctx.style !== next.ctx.style
        of = next
        if (content || restyled || shape?.row != row) shape = null
        ctx.ticker.changed(this)
        invalidateDraw()
        if (content) invalidateSemantics()
    }

    override fun onAttach() = ctx.ticker.add(this)

    override fun onDetach() = ctx.ticker.remove(this)

    override fun nextChange(now: Long): Long = Ticker.nextLabel(row, now)

    override fun onTick(now: Long) {
        val label = ctx.style.rowLabel(row, now)
        if (label == shape?.label) return
        shape = null
        invalidateDraw()
        if (!row.working || row.shown != null) invalidateSemantics()
    }

    override fun ContentDrawScope.draw() {
        val outline = of.outline
        val s = shape?.takeIf { it.machine == ctx.machineMark(row) } ?: ctx.shape(row, outline).also { shape = it }
        val indent = if (outline == null) 0f else ctx.grouped.indent
        if (of.line) {
            val x = ctx.style.textLeft(s.slim) + indent - of.inset - 1.dp.toPx()
            drawRect(ctx.theme.stroke.subtle, Offset(x, 0f), Size(size.width - x, hairline()))
        }
        val dimmed = if (row.syncDimmed) DIMMED else null
        if (outline != null) rail(outline)
        if (dimmed != null) {
            // T3's SYNC_DIMMED_STYLE: only the row's content; the rule above stays.
            val canvas = drawContext.canvas
            canvas.saveLayer(Rect(Offset.Zero, size), dimmed)
            content(s, outline, indent)
            drawContent()
            canvas.restore()
        } else {
            content(s, outline, indent)
            drawContent()
        }
    }

    /** T3's `ThreadGroupRail`: down from the heading, a round elbow into the middle of the row, and on to the next one. */
    private fun ContentDrawScope.rail(outline: GroupOutline) {
        val style = ctx.style
        drawGroupTint(ctx.theme, outline.icon, style.gutter / 2 - of.inset, style.width - style.gutter / 2 - of.inset, top = false, bottom = outline.last)
        val color = ctx.theme.text.primary.copy(alpha = if (ctx.theme.dark) 0.2f else 0.3f)
        val x = style.groupLineX - of.inset
        val middle = size.height / 2
        val r = style.groupElbow / 2
        val pen = Stroke(style.groupLine)
        drawLine(color, Offset(x, 0f), Offset(x, if (outline.last) middle - r else size.height), style.groupLine)
        drawArc(color, 90f, 90f, false, Offset(x, middle - 2 * r), Size(2 * r, 2 * r), style = pen)
        drawLine(color, Offset(x + r, middle), Offset(x + style.groupElbow, middle), style.groupLine)
    }

    private fun ContentDrawScope.content(s: RowShape, outline: GroupOutline?, indent: Float) {
        if (outline == null) return ctx.painter.draw(this, s, of.inset, of.picked)
        ctx.grouped.painter.draw(this, s, of.inset - indent, of.picked)
    }

    override fun SemanticsPropertyReceiver.applySemantics() {
        val r = row
        val handler = ctx.handler
        contentDescription = speak(r, ctx.machineName(r), ctx.shapes.now())
        // T3: while selecting a row is a checkbox and offers nothing else.
        if (of.picked != null) {
            role = Role.Checkbox
            toggleableState = ToggleableState(of.picked == true)
            stateDescription = if (of.picked == true) "Selected" else "Not selected"
            return
        }
        customActions = buildList {
            for (b in swipeButtons(r, RowChoices.swipes)) add(CustomAccessibilityAction(b.word) { handler.swiped(r, b.act, Rect.Zero); true })
            if (r.marks.pull != null) add(CustomAccessibilityAction("Pull request") { handler.badge(r, BadgeKind.Pull); true })
            if (r.marks.issue != null) add(CustomAccessibilityAction("Issue") { handler.badge(r, BadgeKind.Issue); true })
        }
    }
}

private val DIMMED = Paint().apply { alpha = 0.76f }

/** The swipe's first button, as T3 names it (`thread-list-v2-items.tsx` primaryAction). */
internal fun primaryWord(row: InboxRow): String = when (row.bucket) {
    Bucket.Snoozed -> "Wake"
    Bucket.Settled -> "Un-settle"
    else -> "Settle"
}
