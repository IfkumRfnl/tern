package dev.terncode.spike.s4

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** What a driver needs from a scene on screen. */
internal class SceneHandle(
    val env: RenderEnv,
    val list: LazyListState,
    val fling: FlingBehavior,
    val items: Int,
    val window: BoxWindow?,
    val stream: StreamSource?,
    val cells: StreamCells?,
)

@Composable
internal fun SpikeScene(args: SpikeArgs, env: RenderEnv, content: Content, drive: suspend (SceneHandle) -> Unit) {
    val page = Modifier.fillMaxSize().background(Color(env.palette.bgBase)).safeDrawingPadding()
    if (args.scene == "stream") StreamScene(args, env, content, page, drive)
    else ListScene(env, content, page, drive)
}

/** Timeline and code: one item per entry, everything already flattened. */
@Composable
private fun ListScene(env: RenderEnv, content: Content, page: Modifier, drive: suspend (SceneHandle) -> Unit) {
    val state = rememberLazyListState()
    val fling = ScrollableDefaults.flingBehavior()
    val items = content.items
    val window = remember { if (env.code != Mode.COMPOSE || env.prose != Mode.COMPOSE) BoxWindow(items, env) else null }
    if (window != null) {
        LaunchedEffect(Unit) { window.launchIn(this) }
        LaunchedEffect(Unit) {
            snapshotFlow { shown(state) }.collect { window.moveTo((it shr 32).toInt(), it.toInt()) }
        }
    }
    LazyColumn(page, state) {
        items(items.size, { items[it].key }, { items[it].block.type }) { BlockView(env, items[it].block) }
    }
    LaunchedEffect(Unit) { drive(SceneHandle(env, state, fling, items.size, window, null, null)) }
}

/** First and last item on screen in one number; nothing on screen gives an empty range. */
private fun shown(state: LazyListState): Long {
    val v = state.layoutInfo.visibleItemsInfo
    val first = v.firstOrNull()?.index ?: 0
    return first.toLong() shl 32 or (v.lastOrNull()?.index ?: (first - 1)).toLong().and(0xFFFFFFFFL)
}

/** The growing message at the bottom of a reversed list, the history above it. */
@Composable
private fun StreamScene(
    args: SpikeArgs,
    env: RenderEnv,
    content: Content,
    page: Modifier,
    drive: suspend (SceneHandle) -> Unit,
) {
    val state = rememberLazyListState()
    val fling = ScrollableDefaults.flingBehavior()
    val cells = remember { StreamCells() }
    val variant = args.streamVariant ?: return
    val source = remember { StreamSource(env, variant, content.streamText, args.chunk) }
    val history = content.items
    val follow = env.dims.dp(48f)
    LaunchedEffect(Unit) {
        source.out.collect { frame ->
            val atBottom = state.firstVisibleItemIndex == 0 && state.firstVisibleItemScrollOffset < follow
            // A growing last item stays anchored by itself; only a new item needs the list to move.
            if (cells.apply(frame) && atBottom) state.requestScrollToItem(0)
        }
    }
    LazyColumn(page, state, reverseLayout = true) {
        if (variant.whole) {
            item("whole", 99) { WholeMessage(env, cells) }
        } else {
            val n = cells.count
            items(n, { (n - 1 - it).toLong() }, { 100 }) { i -> StreamItem(env, cells, n - 1 - i, variant.direct) }
        }
        val h = history.size
        items(h, { -1L - it }, { history[h - 1 - it].block.type }) { BlockView(env, history[h - 1 - it].block) }
    }
    LaunchedEffect(Unit) { drive(SceneHandle(env, state, fling, history.size, null, source, cells)) }
}

/** With [direct] an update is read while measuring and drawing only: nothing is recomposed. */
@Composable
private fun StreamItem(env: RenderEnv, cells: StreamCells, i: Int, direct: Boolean) {
    val cell = cells.cell(i) ?: return
    if (direct) {
        val initial = remember(cell) { Snapshot.withoutReadObservation { cell.value } }
        DrawnBlock(env, initial) { cell.value }
    } else {
        BlockView(env, cell.value)
    }
}

@Composable
private fun WholeMessage(env: RenderEnv, cells: StreamCells) {
    BasicText(
        cells.whole,
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        env.styles.style(Role.BODY),
    )
}
