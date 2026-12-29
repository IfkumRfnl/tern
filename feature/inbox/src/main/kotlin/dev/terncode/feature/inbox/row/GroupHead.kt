// After T3 Code apps/mobile/src/features/threads/thread-list-items.tsx (ThreadListGroupHeader) at bd8b92385. MIT, see NOTICE.
package dev.terncode.feature.inbox.row

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import dev.terncode.design.icons.Icons
import dev.terncode.design.icons.drawIcon
import dev.terncode.design.tokens.Motion
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.inbox.model.GroupDot
import dev.terncode.feature.inbox.model.GroupHead
import dev.terncode.feature.inbox.model.snoozeWake
import kotlinx.coroutines.delay

private val MORE = 18.dp
private val CHEVRON = 14.dp
private val SMALL = 11.dp

/** How wide, from the row's end, a tap opens the group's menu instead of folding it. */
internal val GROUP_MORE = 48.dp

/**
 * A thread group's heading as a row of its own: the fold's arrow, the group's icon and name, and at its end what a folded
 * group has to say, when it wakes, its pull requests, how many threads it has and ⋯ for what can be done to all of them.
 * [inset]: how far in the card's edge stands.
 */
@Composable
internal fun GroupHeadBody(head: GroupHead, ctx: RowContext, inset: Float, modifier: Modifier = Modifier) {
    val style = ctx.style
    val theme = ctx.theme
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    if (head.wakesAt > 0) LaunchedEffect(head.wakesAt) {
        while (true) {
            now = System.currentTimeMillis()
            delay(MINUTE - now.mod(MINUTE))
        }
    }
    val shape = remember(head, style, now) { HeadShape(head, style, now) }
    val turn by animateFloatAsState(if (head.folded) -90f else 0f, tween(Motion.FADE_MS, easing = Motion.ease), label = "fold")
    val handler = ctx.handler
    Layout(
        modifier
            .semantics {
                contentDescription = "Group ${head.group.name}, ${head.count} ${if (head.members.size == 1) "thread" else "threads"}"
                role = Role.Button
                if (head.foldable) stateDescription = if (head.folded) "Collapsed" else "Expanded"
                customActions = buildList {
                    add(CustomAccessibilityAction("Group actions") { handler.groupMenu(head, Rect.Zero); true })
                    add(CustomAccessibilityAction("${groupWord(head.bucket)} group") { handler.groupPrimary(head); true })
                    if (groupSnoozes(head)) add(CustomAccessibilityAction("Snooze group") { handler.groupSnoozeMenu(head, Rect.Zero); true })
                }
            }
            .drawBehind {
                val x0 = -inset
                val middle = size.height / 2
                drawGroupTint(theme, head.group.icon, x0 + style.gutter / 2, x0 + style.width - style.gutter / 2, top = true, bottom = head.folded)
                val left = x0 + style.left(false)
                if (head.foldable) {
                    val c = CHEVRON.toPx()
                    rotate(turn, Offset(left + c / 2, middle)) { drawIcon(Icons.ChevronDown, theme.text.tertiary, Offset(left, middle - c / 2), CHEVRON) }
                }
                head.group.icon?.let { drawGroupIcon(style.inks, it, head.group.name, Offset(x0 + shape.iconX, middle - 9.dp.toPx())) }
                val ink = style.inks.group
                ink.draw(this, shape.name, x0 + shape.nameX, middle - ink.height / 2, theme.text.primary)
                val more = MORE.toPx()
                drawIcon(Icons.More, theme.text.tertiary, Offset(x0 + style.width - style.gutter - more, middle - more / 2), MORE)
                val meta = style.inks.ago
                val top = middle - meta.height / 2
                meta.draw(this, shape.count, x0 + shape.countX, top, theme.text.tertiary)
                shape.pulls?.let {
                    meta.draw(this, it, x0 + shape.pullsX, top, theme.text.tertiary)
                    drawIcon(Icons.PullRequest, theme.text.tertiary, Offset(x0 + shape.pullsX - style.pullGap - SMALL.toPx(), middle - SMALL.toPx() / 2), SMALL)
                }
                shape.wake?.let {
                    meta.draw(this, it, x0 + shape.wakeX, top, theme.accent.text)
                    drawIcon(Icons.Clock, theme.accent.text, Offset(x0 + shape.wakeX - style.pullGap - SMALL.toPx(), middle - SMALL.toPx() / 2), SMALL)
                }
                head.dot?.let { drawCircle(dotColor(theme, it), 3.dp.toPx(), Offset(x0 + shape.dotX, middle)) }
            },
    ) { _, c -> layout(c.maxWidth, style.groupHead.toInt()) {} }
}

/** Where everything on the heading stands, from the list's own edge: from its end inwards, the name takes the rest. */
private class HeadShape(head: GroupHead, style: RowStyle, now: Long) {
    private val dp = style.density.density
    private val meta = style.inks.ago
    private val gap = 8 * dp
    val count: Line = meta.line(head.count)
    val countX = style.width - style.gutter - MORE.value * dp - gap - count.width
    val pulls: Line? = if (head.pulls > 0) meta.line("${head.pulls}") else null
    val pullsX = countX - gap - (pulls?.width ?: 0f)
    private val beforePulls = if (pulls == null) countX else pullsX - style.pullGap - SMALL.value * dp
    val wake: Line? = if (head.wakesAt > 0) meta.line(snoozeWake(head.wakesAt, now)) else null
    val wakeX = beforePulls - gap - (wake?.width ?: 0f)
    private val beforeWake = if (wake == null) beforePulls else wakeX - style.pullGap - SMALL.value * dp
    val dotX = beforeWake - gap - 3 * dp
    private val end = if (head.dot == null) beforeWake else dotX - 3 * dp

    /** The name starts where the rows' titles do; an icon stands before it. */
    val iconX = if (head.foldable) style.textLeft(false) else style.left(false)
    val nameX = if (head.group.icon == null) iconX else iconX + 18 * dp + gap
    val name: Line = style.inks.group.fit(head.group.name, end - gap - nameX)
}

private fun dotColor(theme: Theme, dot: GroupDot) = when (dot) {
    GroupDot.Attention -> theme.status.warning
    GroupDot.Failed -> theme.status.dangerText
    GroupDot.Working -> theme.accent.text
    GroupDot.Unread -> theme.status.success
}

private const val MINUTE = 60_000L
