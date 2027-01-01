package dev.terncode.feature.thread.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.Text
import dev.terncode.design.icons.Icons
import dev.terncode.design.tokens.Motion
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.feature.thread.ThreadHost
import dev.terncode.feature.thread.ThreadModel
import dev.terncode.feature.thread.historyLaidOut
import dev.terncode.feature.thread.historyPulled
import dev.terncode.feature.thread.historyScrolled
import dev.terncode.feature.thread.model.BlockKey
import dev.terncode.feature.thread.model.StatusLine
import dev.terncode.feature.thread.view.ViewPhase
import kotlinx.coroutines.delay

/**
 * The timeline. Its end is at the bottom; older history comes in above without moving anything. [line]: a line that closes
 * the feed (background work, snooze, settling), as T3 ends its feed with them.
 */
@Composable
internal fun ThreadList(theme: Theme, model: ThreadModel, bar: BarState, actions: ItemActions, host: ThreadHost, line: @Composable (StatusLine) -> Unit) {
    val density = LocalDensity.current.density
    val kept = remember(model) { KeptHeight() }
    val moves = remember(model, bar, density) { Moves(model, bar, density) }
    Watch(model)
    LaunchedEffect(model) { model.lift.run() }
    SpokenWords(model, host.aloud)
    val frame by model.source.frame.collectAsState()
    val lines = frame.bars.lines
    val handoff = frame.handoff
    Lines(model, lines.size + if (handoff != null) 1 else 0)
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + HEIGHT + 8.dp
    Box(Modifier.fillMaxSize().fingers(model).nestedScroll(moves)) {
        // Read here: other items are the one thing that composes the list again.
        model.version
        val items = model.items
        // What comes after the screen was seen without it comes softly.
        val there = remember(model) { Animatable(if (items.size > 0) 1f else 0f) }
        LaunchedEffect(there, items.size > 0) { if (items.size > 0) there.animateTo(1f, tween(Motion.FADE_MS, easing = Motion.ease)) }
        // As in the official app, a thread that is shorter than the screen stands at the composer.
        LazyColumn(Modifier.fillMaxSize().graphicsLayer { alpha = there.value }.keepsEnd(model, kept), model.list, PaddingValues(top = top + ABOVE, bottom = 16.dp), verticalArrangement = Arrangement.Bottom) {
            items(items.size, { items[it].key }, { kindOf(items[it]) }) { i ->
                // Of the first item: the list's items are the thread's blocks and nothing else.
                if (i == 0) EarlierButton(theme, model)
                val block = items[i]
                val cell = remember(block.key) { model.cell(block) }
                // The list that is composed is told of other items only: what is in them may be newer by now.
                cell.show(model.newest(i, block))
                Box(Modifier.appears(model, cell).lit(theme, model, block.key.entry)) { Item(theme, model, block, cell, actions) }
            }
            model.live?.let { row -> if (items.size > 0) item(LIVE, LIVE) { LiveRowItem(theme, model, row, items.entries.last().kind) } }
            if (items.size > 0 && handoff != null) item(HANDOFF, HANDOFF) { HandoffRow(theme, "Context handoff pending", handoff, bad = false, Modifier.covers(theme, model).padding(top = 8.dp)) }
            if (items.size > 0) for (l in lines) item(LINE + l.key, LINE) { Box(Modifier.covers(theme, model)) { line(l) } }
        }
        SelectionLayer(theme, model, actions)
        if (items.size == 0) {
            val unopened = frame.unopened
            if (unopened != null && model.phase != ViewPhase.Live && model.phase != ViewPhase.Deleted) UnopenedState(theme, unopened, model, host, Modifier.padding(top = top))
            else Nothing(theme, model, Modifier.padding(top = top))
            Column(Modifier.padding(top = top)) { EarlierButton(theme, model) }
        }
    }
}

/** What the list says about itself after each layout. */
@Composable
private fun Watch(model: ThreadModel) {
    LaunchedEffect(model) {
        snapshotFlow {
            val info = model.list.layoutInfo
            val first = info.visibleItemsInfo.firstOrNull()
            val last = info.visibleItemsInfo.lastOrNull()
            Window(first?.index ?: 0, last?.index ?: -1, info.totalItemsCount, first?.key, last?.key)
        }.collect {
            if (it.total == model.size + model.after) model.renderer.moveTo(model.items, it.first, it.last)
            model.laidOut()
            model.readFollow()
            model.historyLaidOut()
        }
    }
}

/** The lines are the last items: the list counts them, and an end that was followed shows them as they come. */
@Composable
private fun Lines(model: ThreadModel, lines: Int) {
    val count = if (model.size > 0) lines else 0
    SideEffect { model.lines = count }
    LaunchedEffect(model, count) { if (count > 0 && model.follow.follows) model.toEnd() }
}

private const val LINE = "line:"
private const val LIVE = "live"
private const val HANDOFF = "handoff"

/** As in the official app: earlier messages come as the list is scrolled up to them ([historyScrolled]); the button is there too, and says why they did not. */
@Composable
private fun EarlierButton(theme: Theme, model: ThreadModel) {
    val page = model.earlier
    if (!page.more && page.error == null) return
    DisposableEffect(model) { onDispose { model.aboveFirst = 0 } }
    Column(
        Modifier.fillMaxWidth().onSizeChanged { model.aboveFirst = it.height }.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
        Arrangement.spacedBy(6.dp),
        Alignment.CenterHorizontally,
    ) {
        if (page.more) Button(
            theme, if (page.loading) "Loading earlier activity…" else "Load earlier activity",
            icon = Icons.ArrowUp, small = true, enabled = !page.loading, onClick = model::loadEarlier,
        )
        page.error?.let { Text(it, Type.labelM, theme.text.secondary, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
    }
}

private data class Window(val first: Int, val last: Int, val total: Int, val firstKey: Any?, val lastKey: Any?)

/** Counts the fingers that are down, without taking anything from them. */
private fun Modifier.fingers(model: ThreadModel): Modifier = pointerInput(model) {
    awaitPointerEventScope {
        var down = 0
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val now = event.changes.count { it.pressed }
            val isFirst = down == 0 && now > 0
            while (down < now) {
                model.follow.fingerDown()
                model.touched()
                down++
            }
            // What glides is held where the finger meets it.
            if (isFirst) model.lift.hold().let { if (it > 0f) model.list.dispatchRawDelta(-it) }
            while (down > now) {
                model.follow.fingerUp()
                down--
            }
            model.selection.touching = now > 0
            // What grew under the finger is caught up with; not under a selection, which would move away from its bar.
            if (now == 0 && model.follow.follows && !model.list.isScrollInProgress && !model.selection.active) model.toEnd()
        }
    }
}

/**
 * When the keyboard or the dock takes room away, an end that was in sight stays in sight. Decided before the list is measured.
 * What else moves the entries while the end is followed is made good by the [Lift], so that they glide. The list is laid
 * out [ABOVE] the screen too: that is where a lifted list comes from.
 */
private fun Modifier.keepsEnd(model: ThreadModel, kept: KeptHeight): Modifier {
    return layout { m, c ->
        val above = ABOVE.roundToPx()
        model.lift.most = above + HEIGHT.toPx()
        // Read here and not followed: the list is what is measured.
        var grown = 0
        Snapshot.withoutReadObservation {
            if (c.maxHeight != kept.height) {
                if (kept.height >= 0) grown = c.maxHeight - kept.height
                if (kept.height >= 0 && model.follow.sticks) model.toEnd()
                kept.height = c.maxHeight
            }
            kept.before(model.list.layoutInfo, c.maxWidth)
        }
        val p = m.measure(Constraints(c.minWidth, c.maxWidth, c.maxHeight + above, c.maxHeight + above))
        Snapshot.withoutReadObservation { model.measured(kept.movedUp(model.list.layoutInfo, c.maxWidth), grown) }
        layout(p.width, c.maxHeight) { p.place(0, -above) }
    }
}

/** So much of the list is there above the screen. */
internal val ABOVE = 200.dp

/** Where the entries stood before a layout, measured from the end of the list: what the keyboard does to that is nothing. */
private class KeptHeight(var height: Int = -1) {
    private var width = -1
    private val keys = ArrayList<Any>()
    private val offsets = ArrayList<Int>()

    fun before(info: LazyListLayoutInfo, wide: Int) {
        keys.clear()
        offsets.clear()
        if (wide == width) for (i in info.visibleItemsInfo) {
            keys += i.key
            offsets += i.offset - info.viewportEndOffset
        }
        width = wide
    }

    /** How far the last entry that was there before and still is has gone up; null where none is. */
    fun movedUp(info: LazyListLayoutInfo, wide: Int): Int? {
        if (wide != width) return null
        val now = info.visibleItemsInfo
        for (i in now.indices.reversed()) {
            val key = now[i].key
            if (key !is BlockKey) continue
            val at = keys.lastIndexOf(key)
            if (at >= 0) return offsets[at] - (now[i].offset - info.viewportEndOffset)
        }
        return null
    }
}

/** Moves of the list that came from the user's hand, and what is left of them in a fling. */
private class Moves(private val model: ThreadModel, private val bar: BarState, private val density: Float) : NestedScrollConnection {
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        val delta = -consumed.y / density
        // T3: a pull down at the very top asks for what is above.
        if (source == NestedScrollSource.UserInput && available.y > PULL && !model.list.canScrollBackward) model.historyPulled()
        // An output that scrolls inside its own frame is not the list.
        if (delta == 0f || !model.list.isScrollInProgress) return Offset.Zero
        if (source == NestedScrollSource.UserInput) model.spoken.userMoved()
        model.historyScrolled(-consumed.y)
        val left = model.leftPixels() / density
        model.follow.moved(delta, left)
        model.readFollow()
        bar.moved(delta, top(), left)
        return Offset.Zero
    }

    private fun top(): Float = if (model.list.firstVisibleItemIndex > 0) Float.MAX_VALUE else model.list.firstVisibleItemScrollOffset / density

    private companion object {
        /** Pixels of a pull past the top that count as one. */
        const val PULL = 1f
    }
}

/** No rows yet: the shape of a thread, or why there will be none. */
@Composable
private fun Nothing(theme: Theme, model: ThreadModel, modifier: Modifier) {
    val phase = model.phase
    val words = when {
        phase == ViewPhase.Deleted -> "This thread was deleted"
        model.error != null -> model.error.orEmpty()
        phase == ViewPhase.Live -> "Nothing here yet"
        else -> null
    }
    if (words != null) {
        Box(modifier.fillMaxSize().padding(horizontal = 32.dp), Alignment.Center) { Text(words, Type.bodyM, theme.text.secondary) }
        return
    }
    val color = theme.bg.raised
    // It is still coming: only the first moment needs no words.
    val isSlow by produceState(false) {
        delay(SLOW_MILLIS)
        value = true
    }
    if (isSlow) Box(modifier.fillMaxSize().padding(top = 224.dp, start = 16.dp, end = 16.dp)) {
        Text("Still loading, the connection is slow", Type.bodyM, theme.text.tertiary, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
    Spacer(
        modifier.fillMaxSize().semantics { contentDescription = "Loading" }.drawBehind {
            val x = 16.dp.toPx()
            val w = size.width - 2 * x
            drawRoundRect(color, Offset(x, 0f), Size(w, 72.dp.toPx()), CornerRadius(20.dp.toPx()))
            for ((i, part) in SKELETON.withIndex()) {
                drawRoundRect(color, Offset(x, (104 + i * 28).dp.toPx()), Size(w * part, 12.dp.toPx()), CornerRadius(6.dp.toPx()))
            }
        },
    )
}

private const val SLOW_MILLIS = 6_000L
private val SKELETON = floatArrayOf(1f, 0.92f, 0.97f, 0.6f)
