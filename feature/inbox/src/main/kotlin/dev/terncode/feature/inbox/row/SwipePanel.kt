package dev.terncode.feature.inbox.row

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.dp
import dev.terncode.design.icons.IconShape
import dev.terncode.design.icons.Icons
import dev.terncode.design.icons.drawIcon
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.inbox.model.Bucket
import dev.terncode.feature.inbox.model.GroupHead
import dev.terncode.feature.inbox.model.InboxRow
import dev.terncode.feature.inbox.model.SwipeAct
import dev.terncode.feature.inbox.model.SwipeChoice
import dev.terncode.feature.inbox.model.canSnooze
import dev.terncode.feature.inbox.row.SwipeRules.CIRCLE
import dev.terncode.feature.inbox.row.SwipeRules.ICON
import dev.terncode.feature.inbox.row.SwipeRules.LABEL_GAP
import dev.terncode.feature.inbox.row.SwipeRules.LABEL_HEIGHT
import dev.terncode.feature.inbox.row.SwipeRules.SLOT
import kotlin.math.max

/** [primary]: in the accent's fill, and what a full swipe does; else the plain one. [danger]: in red. */
internal class SwipeButton(val word: String, val icon: IconShape, val primary: Boolean, val act: SwipeAct = SwipeAct.Settle, val danger: Boolean = false)

/** The chosen buttons for this row; without a first one the second stands alone, and a full swipe does nothing. */
internal fun swipeButtons(row: InboxRow, choice: SwipeChoice): List<SwipeButton> {
    val (first, second) = choice.of(row)
    return listOfNotNull(first?.let { button(row, it, primary = true) }, second?.let { button(row, it, primary = false) })
}

private fun button(row: InboxRow, act: SwipeAct, primary: Boolean): SwipeButton = when (act) {
    SwipeAct.Settle -> SwipeButton(primaryWord(row), when (row.bucket) {
        Bucket.Snoozed -> Icons.Clock
        Bucket.Settled -> Icons.Undo
        else -> Icons.Check
    }, primary, act)
    SwipeAct.Snooze -> SwipeButton("Snooze", Icons.Clock, primary, act)
    SwipeAct.Pin -> SwipeButton(if (row.place.pinned) "Unpin" else "Pin", Icons.Pin, primary, act)
    SwipeAct.Copy -> SwipeButton("Copy", Icons.Link, primary, act)
    SwipeAct.Unread -> SwipeButton("Unread", Icons.Mail, primary, act)
}

/** A group heading's buttons: the same, for every thread of the group there; Snooze when all of them can be snoozed (T3 web). */
internal fun swipeButtons(head: GroupHead): List<SwipeButton> {
    val first = SwipeButton(groupWord(head.bucket), when (head.bucket) {
        Bucket.Snoozed -> Icons.Clock
        Bucket.Settled -> Icons.Undo
        else -> Icons.Check
    }, primary = true)
    return if (groupSnoozes(head)) listOf(first, SwipeButton("Snooze", Icons.Clock, primary = false, SwipeAct.Snooze)) else listOf(first)
}

/** The heading's first action: Wake, Un-settle or Settle. */
internal fun groupWord(bucket: Bucket): String = when (bucket) {
    Bucket.Snoozed -> "Wake"
    Bucket.Settled -> "Un-settle"
    else -> "Settle"
}

internal fun groupSnoozes(head: GroupHead): Boolean = head.bucket != Bucket.Snoozed && head.members.all { it.canSnooze }

/** How far a row has slid ([reveal], px), where a full swipe begins ([full], px), the buttons' own opacity and the one held. */
internal class Reveal(val reveal: Float, val full: Float, val fade: Float, val pressed: Int)

/**
 * What a swiped row uncovers, as T3 draws it (`thread-swipe-actions.tsx`, `SwipeActionButton`): the row's own background,
 * and at the edge one slot of 58 dp per button, a round button with its word under it. They come in as the row slides;
 * past the buttons the first one stretches into a pill under which the second slides and fades.
 */
internal object SwipePanel {
    fun draw(scope: DrawScope, painter: RowPainter, buttons: List<SwipeButton>, under: Color, at: Reveal) = with(scope) {
        drawRect(under, Offset(size.width - at.reveal, 0f), Size(at.reveal, size.height))
        if (at.fade <= 0f) return@with
        // The stretching one lies on top.
        for (i in buttons.indices.reversed()) button(painter, buttons, i, at)
    }

    private fun DrawScope.button(painter: RowPainter, buttons: List<SwipeButton>, i: Int, at: Reveal) {
        val b = buttons[i]
        val slot = SLOT.dp.toPx()
        val all = slot * buttons.size
        val r = at.reveal
        val stretches = i == 0
        val (from, to) = if (stretches && buttons.size == 2) slot * 0.55f to all * 0.85f else 8.dp.toPx() to slot * 0.72f
        val entry = unit((r - from) / (to - from))
        val stretch = max(r - all, 0f)
        val fullness = unit((r - all) / (at.full + 20.dp.toPx() - all))
        val alpha = (if (stretches) entry else entry * (1f - fullness)) * at.fade * if (at.pressed == i) 0.72f else 1f
        if (alpha <= 0.01f) return
        val cx = size.width - all + slot * (i + 0.5f)
        val shift = (1f - entry) * SwipeRules.ENTRY_SLIDE.dp.toPx() - if (stretches) 0f else stretch
        translate(shift, 0f) {
            scale(SwipeRules.ENTRY_SCALE + (1f - SwipeRules.ENTRY_SCALE) * entry, Offset(cx, size.height / 2)) {
                face(painter, b, cx, if (stretches) stretch else 0f, alpha, at)
                word(painter, b, cx, stretches, stretch, alpha, at)
            }
        }
    }

    /** The circle, a pill once it stretches leftwards, and its icon, which moves with the pill's middle. */
    private fun DrawScope.face(painter: RowPainter, b: SwipeButton, cx: Float, stretch: Float, alpha: Float, at: Reveal) {
        val theme = painter.theme
        val c = CIRCLE.dp.toPx()
        val top = top()
        drawRoundRect(fill(theme, b), Offset(cx - c / 2 - stretch, top), Size(c + stretch, c), CornerRadius(c / 2), alpha = alpha)
        val armed = unit((at.reveal - at.full) / 20.dp.toPx())
        val icon = ICON.dp.toPx()
        val x = cx - icon / 2 - stretch * (0.5f + armed * 0.5f)
        drawIcon(b.icon, ink(theme, b), Offset(x, top + (c - icon) / 2), ICON.dp, alpha)
    }

    private fun DrawScope.word(painter: RowPainter, b: SwipeButton, cx: Float, stretches: Boolean, stretch: Float, alpha: Float, at: Reveal) {
        val words = painter.style.inks.swipeWord
        val shown = if (stretches) {
            unit(1f - (at.reveal - (at.full - 24.dp.toPx())) / 24.dp.toPx())
        } else {
            // Gone before its circle reaches the pill, or it would run into the pill's word.
            unit(1f - stretch / (SLOT - CIRCLE).dp.toPx())
        }
        if (shown * alpha <= 0.01f) return
        val line = words.line(b.word)
        val x = cx - line.width / 2 - if (stretches) stretch * 0.5f else 0f
        val y = top() + CIRCLE.dp.toPx() + LABEL_GAP.dp.toPx() + (LABEL_HEIGHT.dp.toPx() - words.height) / 2
        words.draw(this, line, x, y, painter.theme.text.secondary.copy(alpha = shown * alpha))
    }

    /** The circle and its word, in the middle of the row's height. */
    private fun DrawScope.top() = (size.height - (CIRCLE + LABEL_HEIGHT).dp.toPx()) / 2

    private fun fill(theme: Theme, b: SwipeButton) = if (b.danger) theme.status.danger else if (b.primary) theme.accent.fill else theme.stroke.strong

    private fun ink(theme: Theme, b: SwipeButton) = if (b.danger) Color.White else if (b.primary) theme.accent.onFill else theme.text.primary

    private fun unit(v: Float) = v.coerceIn(0f, 1f)
}
