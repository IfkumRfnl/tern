package dev.terncode.feature.inbox.list

import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.drawSurface
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Motion
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.edge
import dev.terncode.feature.inbox.model.Bucket
import dev.terncode.feature.inbox.model.GroupHead
import dev.terncode.feature.inbox.model.RequestKind
import dev.terncode.feature.inbox.row.GROUP_MORE
import dev.terncode.feature.inbox.row.GroupHeadBody
import dev.terncode.feature.inbox.row.RequestButtons
import dev.terncode.feature.inbox.row.RowContext
import dev.terncode.feature.inbox.row.RowTouch
import dev.terncode.feature.inbox.row.ThreadRowBody
import dev.terncode.feature.inbox.row.swipe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs

/** What the parts of the list that are not rows report. */
internal interface ListHandler {
    fun fold(bucket: Bucket)
    fun loadOlder()

    /** A tap on a thread group's heading: its threads fold away or come back. */
    fun foldGroup(head: GroupHead)

    /** From the empty inbox, when no machine is there. */
    fun addEnvironment() = Unit
}

private val Appear = tween<Float>(Motion.FADE_MS, easing = Motion.ease)
private val Travel = tween<IntOffset>(Motion.NAV_MS, easing = Motion.ease)

/** Rows travel to their new place and new ones fade in; a row that an action moves slides off and folds first (row/Swipe.kt). */
@Composable
internal fun InboxList(state: InboxListState, ctx: RowContext, handler: ListHandler, modifier: Modifier = Modifier, extra: Dp = 0.dp) {
    val entries = state.items
    val scope = rememberCoroutineScope()
    // A scroll closes the row that stands open (T3 HomeScreen `handleScrollBeginDrag`).
    LaunchedEffect(state.scroll, ctx.open) { snapshotFlow { state.scroll.isScrollInProgress }.collect { if (it) ctx.open.close() } }
    val padding = remember(extra) { PaddingValues(bottom = 12.dp + extra) }
    key(state.remade) {
        LazyColumn(modifier.watchFingers(state, scope), state.scroll, padding) {
            items(entries.size, key = { entries[it].key }, contentType = { kindOf(entries[it]) }) { i ->
                Entry(entries[i], state, ctx, handler)
            }
        }
    }
}

private fun kindOf(item: InboxItem): Any = when (item) {
    is InboxItem.Header -> "header"
    is InboxItem.Row -> when {
        item.slice == null -> "row"
        hasButtons(item) -> "asking"
        else -> "card"
    }
    is InboxItem.Group -> if (item.slice == null) "group" else "group-card"
    is InboxItem.Fold -> "fold"
    is InboxItem.Space -> "space"
    InboxItem.UnsentHeader -> "header"
    is InboxItem.Unsent -> "unsent"
    is InboxItem.LoadOlder -> "more"
    InboxItem.Empty -> "empty"
}

private fun hasButtons(item: InboxItem.Row): Boolean = item.row.request.let { it != null && it.kind != RequestKind.Question }

@Composable
private fun LazyItemScope.Entry(item: InboxItem, state: InboxListState, ctx: RowContext, handler: ListHandler) {
    val place = Modifier.animateItem(Appear, Travel, null)
    when (item) {
        is InboxItem.Header -> ListHeader(ctx.theme, item, place)
        is InboxItem.Row -> if (item.slice == null) FlatRow(item, state, ctx, place) else CardRow(item, item.slice, state, ctx, place)
        is InboxItem.Group -> GroupRow(item, state, ctx, handler, place)
        is InboxItem.Fold -> FoldRow(ctx.theme, item, place) { handler.fold(item.bucket) }
        is InboxItem.Space -> Spacer(place.height(if (item.top) 4.dp else 12.dp))
        InboxItem.UnsentHeader -> UnsentHeader(ctx.theme, top = true, place)
        is InboxItem.Unsent -> UnsentRow(item.task, ctx, place)
        is InboxItem.LoadOlder -> LoadOlder(ctx.theme, item.more, place) { handler.loadOlder() }
        InboxItem.Empty -> EmptyInbox(ctx.theme, place, state.state.empty, handler::addEnvironment)
    }
}

/** The whole row is one target: open on a tap, a menu at the finger on a long press. While selecting, a tap picks it, and nothing else. */
@Composable
private fun Modifier.target(item: InboxItem.Row, state: InboxListState, ctx: RowContext, touch: RowTouch, under: Color): Modifier {
    val density = LocalDensity.current.density
    val selecting = ctx.selecting
    if (selecting != null) return tap(ctx.theme, PressLook.Row, role = Role.Checkbox) { if (state.aimed()) selecting.toggle(item.row) }
    return swipe(item.row, ctx, touch, under).tap(
        ctx.theme,
        PressLook.Row,
        onLongClick = { if (state.aimed()) ctx.handler.menu(item.row, touch.anchor(density)) },
        onClick = {
            if (state.aimed()) ctx.badgeAt(item.row, touch.down.x, touch.down.y, item.outline)?.let { ctx.handler.badge(item.row, it) } ?: ctx.handler.open(item.row)
        },
    )
}

@Composable
private fun FlatRow(item: InboxItem.Row, state: InboxListState, ctx: RowContext, modifier: Modifier) {
    val touch = remember { RowTouch() }
    ThreadRowBody(item.row, ctx, 0f, line = false, modifier.target(item, state, ctx, touch, ctx.theme.bg.base), picked(item, ctx), item.outline)
}

private val CardEdge = 6.dp
private val CardLine = 1.dp

@Composable
private fun CardRow(item: InboxItem.Row, slice: Slice, state: InboxListState, ctx: RowContext, modifier: Modifier) {
    val touch = remember { RowTouch() }
    val inset = with(LocalDensity.current) { CardEdge.toPx() + CardLine.toPx() }
    Column(
        modifier
            .padding(horizontal = CardEdge)
            .fillMaxWidth()
            .cardSlice(ctx.theme, slice)
            .padding(start = CardLine, end = CardLine, top = if (slice.first) CardLine else 0.dp, bottom = if (slice.last) CardLine else 0.dp)
            .then(sliceClip(slice))
            .target(item, state, ctx, touch, ctx.theme.bg.raised),
    ) {
        // No rule between a group's heading and its first thread.
        ThreadRowBody(item.row, ctx, inset, line = !slice.first && item.outline?.first != true, picked = picked(item, ctx), outline = item.outline)
        val request = item.row.request
        if (request != null && request.kind != RequestKind.Question) RequestButtons(item.row, request, ctx, touch, state.guardRound, item.outline)
    }
}

/**
 * A thread group's heading: a tap folds the group, its ⋯ or a long press opens the group's menu, a swipe settles (or
 * wakes, or un-settles) all of its threads. While selecting, a tap picks all of them, or none when all are picked.
 */
@Composable
private fun GroupRow(item: InboxItem.Group, state: InboxListState, ctx: RowContext, handler: ListHandler, modifier: Modifier) {
    val touch = remember { RowTouch() }
    val density = LocalDensity.current.density
    val head = item.head
    val slice = item.slice
    val selecting = ctx.selecting
    val under = if (slice == null) ctx.theme.bg.base else ctx.theme.bg.raised
    val target = if (selecting != null) {
        Modifier.tap(ctx.theme, PressLook.Row, role = Role.Checkbox) { if (state.aimed()) selecting.toggleGroup(head.members) }
    } else {
        val menu = { if (state.aimed()) ctx.handler.groupMenu(head, touch.anchor(density)) }
        val inset = if (slice == null) 0f else (CardEdge + CardLine).value * density
        Modifier.swipe(head, ctx, touch, under).tap(ctx.theme, PressLook.Row, onLongClick = menu) {
            val more = !head.foldable || touch.down.x + inset > ctx.style.width - GROUP_MORE.value * density
            if (more) menu() else if (state.aimed()) handler.foldGroup(head)
        }
    }
    if (slice == null) return GroupHeadBody(head, ctx, 0f, modifier.then(target))
    val inset = with(LocalDensity.current) { CardEdge.toPx() + CardLine.toPx() }
    GroupHeadBody(
        head,
        ctx,
        inset,
        modifier
            .padding(horizontal = CardEdge)
            .fillMaxWidth()
            .cardSlice(ctx.theme, slice)
            .padding(start = CardLine, end = CardLine, top = if (slice.first) CardLine else 0.dp, bottom = if (slice.last) CardLine else 0.dp)
            .then(sliceClip(slice))
            .then(target),
    )
}

/** Whether the row is picked, null when nothing is being selected. Read here, so a pick redraws the rows on screen only. */
@Composable
private fun picked(item: InboxItem.Row, ctx: RowContext): Boolean? = ctx.selecting?.selection?.has(item.row.key)

/** Only the corners of the card need a clip, for the press overlay and a swiped row. */
private fun sliceClip(slice: Slice): Modifier {
    if (!slice.first && !slice.last) return Modifier
    val r: Dp = Radius.card - CardLine
    val top = if (slice.first) r else 0.dp
    val bottom = if (slice.last) r else 0.dp
    return Modifier.clip(RoundedCornerShape(top, top, bottom, bottom))
}

/** The raised card in slices: each row draws its part, so the card is as long as it needs and rows stay separate. */
private fun Modifier.cardSlice(theme: Theme, slice: Slice): Modifier = drawBehind {
    val r = Radius.card.toPx()
    val top = if (slice.first) 0f else -2 * r
    val bottom = if (slice.last) size.height else size.height + 2 * r
    clipRect {
        drawSurface(theme.bg.raised, theme.edge, r, Offset(0f, top), Size(size.width, bottom - top))
    }
}

/** Far enough up or down, and straight enough, that the list must have moved with the finger. */
private val Drag = 96.dp

/** Only watches. What a finger pressed is told before the list takes over what waited. */
private fun Modifier.watchFingers(state: InboxListState, scope: CoroutineScope): Modifier = pointerInput(state) {
    fun lift() {
        state.touched(false)
        scope.launch {
            withFrameNanos { }
            state.lifted()
        }
    }
    try {
        awaitPointerEventScope {
            var from: Offset? = null
            var to = Offset.Zero
            var index = 0
            var offset = 0
            while (true) {
                val pressed = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.pressed }
                if (pressed != null) {
                    state.touched(true)
                    if (from == null) {
                        from = pressed.position
                        index = state.scroll.firstVisibleItemIndex
                        offset = state.scroll.firstVisibleItemScrollOffset
                    }
                    to = pressed.position
                } else {
                    val way = to - (from ?: to)
                    from = null
                    if (abs(way.y) > Drag.toPx() && abs(way.y) > 2 * abs(way.x)) state.dragged(way.y, index, offset)
                    lift()
                }
            }
        }
    } finally {
        // The list went away under the finger.
        state.touched(false)
        state.lifted()
    }
}
