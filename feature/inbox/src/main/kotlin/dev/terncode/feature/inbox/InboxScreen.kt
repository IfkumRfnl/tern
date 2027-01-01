package dev.terncode.feature.inbox

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import dev.terncode.feature.inbox.model.ListFilters
import kotlinx.coroutines.flow.combine
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.HairlineProgress
import dev.terncode.design.components.surface
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.paneWidth
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.inbox.bar.CommandBar
import dev.terncode.feature.inbox.bar.SearchPanel
import dev.terncode.feature.inbox.list.InboxList
import dev.terncode.feature.inbox.list.InboxListState
import dev.terncode.feature.inbox.model.InboxEnvironment
import dev.terncode.feature.inbox.model.Scope
import dev.terncode.feature.inbox.row.GroupedRows
import dev.terncode.feature.inbox.row.Machine
import dev.terncode.feature.inbox.row.OpenRow
import dev.terncode.feature.inbox.row.RowChoices
import dev.terncode.feature.inbox.row.RowContext
import dev.terncode.feature.inbox.row.RowPainter
import dev.terncode.feature.inbox.row.RowShapes
import dev.terncode.feature.inbox.row.RowStyle
import dev.terncode.feature.inbox.row.Ticker
import dev.terncode.feature.inbox.settle.ThreadUndo
import dev.terncode.feature.inbox.settle.UndoBar
import dev.terncode.feature.inbox.select.SelectionBar

/** The home screen. [active] is false while another screen covers it: then nothing in it moves or ticks. */
@Composable
fun InboxScreen(theme: Theme, model: InboxModel, overlays: Overlays, active: State<Boolean>) {
    val control = rememberInboxControl(theme, model, overlays)
    val list = model.list
    LaunchedEffect(model) {
        combine(model.source.state, snapshotFlow { model.filter }, snapshotFlow { RowChoices.workingSection }) { state, filter, working ->
            ListFilters.listed(state, filter, working)
        }.collect { list.offer(it) }
    }
    val ctx = rowContext(theme, list, control, active, picking = control.selecting.active)
    TickWhileActive(ctx.ticker, active)
    SelectionEffects(control, list, active)
    val density = LocalDensity.current
    val top = headerHeight(density.fontScale)
    Box(Modifier.fillMaxSize().surface(theme.bg.base)) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars)) {
            Head(theme, control, list)
            control.host.Notice(theme)
            Box(Modifier.weight(1f).fillMaxWidth()) {
                Body(theme, control, ctx)
                HairlineProgress(theme, list.state.syncing)
            }
            Spacer(Modifier.bandRoom())
        }
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars).padding(top = top)) {
            val room = Modifier.weight(1f).fillMaxWidth()
            if (control.search.open) {
                SearchPanel(list.state, control.search, ctx, control::pick, room)
                SearchEffects(control, active)
            } else if (!control.selecting.active) {
                // T3's undo slot, just above the bar; the selection bar stands in its place while selecting.
                Box(room, Alignment.BottomCenter) { UndoBar(theme, ThreadUndo.shared, Modifier.padding(bottom = 8.dp)) }
            } else {
                Spacer(room)
            }
            Band(theme, control, overlays, active)
        }
    }
}

/** The search by itself, above whatever is in front: a command palette. [onClose] is asked for when it is put away without a choice. */
@Composable
fun PaletteScreen(theme: Theme, model: InboxModel, overlays: Overlays, active: State<Boolean>, onClose: () -> Unit) {
    val control = rememberInboxControl(theme, model, overlays)
    val list = model.list
    LaunchedEffect(model) {
        control.search.start()
        model.source.state.collect { list.offer(it) }
    }
    val ctx = rowContext(theme, list, control, active, picking = false)
    var was by remember { mutableStateOf(false) }
    LaunchedEffect(control.search.open) {
        if (was && !control.search.open) onClose()
        was = control.search.open
    }
    Column(Modifier.fillMaxSize().surface(theme.bg.base).windowInsetsPadding(WindowInsets.statusBars)) {
        val room = Modifier.weight(1f).fillMaxWidth()
        if (control.search.open) {
            SearchPanel(list.state, control.search, ctx, control::pick, room)
            SearchEffects(control, active)
        } else Spacer(room)
        Band(theme, control, overlays, active)
    }
}

@Composable
private fun Head(theme: Theme, control: InboxControl, list: InboxListState) {
    val moved = remember(list) {
        derivedStateOf { list.scroll.firstVisibleItemIndex > 0 || list.scroll.firstVisibleItemScrollOffset > 4 }
    }
    val state = list.state
    val working = remember(state.sections) { state.sections.any { s -> s.rows.any { it.atWork } } }
    InboxHeader(
        theme,
        control.scope,
        state.environments,
        state.usage,
        state.syncingThreads,
        working,
        line = { control.scope == Scope.Threads && moved.value },
        onEnvironments = control::openEnvironments,
        open = control::open,
    )
}

/** The list of the scope in front. Switching fades and slides a little; the inbox keeps its place. */
@Composable
private fun Body(theme: Theme, control: InboxControl, ctx: RowContext) {
    val room = Modifier.fillMaxSize().then(control.entering())
    if (control.scope == Scope.Threads) {
        // The selection bar is taller than the command bar: the last rows stay above it.
        val extra = if (control.selecting.active) with(LocalDensity.current) { (control.bandTall - control.bandRest).coerceAtLeast(0).toDp() } else 0.dp
        InboxList(control.model.list, ctx, control, room, extra)
    } else {
        Box(room) { control.host.ScopeList(theme, control.scope) }
    }
}

@Composable
private fun Band(theme: Theme, control: InboxControl, overlays: Overlays, active: State<Boolean>) {
    // Toasts stand above the bar while it is on screen.
    LaunchedEffect(active.value) { overlays.dockHeight = if (active.value) control.bandHeight else 0 }
    Box(
        Modifier
            .fillMaxWidth()
            .onSizeChanged {
                control.bandHeight = it.height
                if (control.selecting.active) control.bandTall = it.height else control.bandRest = it.height
                if (active.value) overlays.dockHeight = it.height
            }
            .surface(theme.bg.base)
            .bandInsets()
            .padding(start = 12.dp, top = 8.dp, end = 12.dp),
    ) {
        // T3 hides its new-thread button while selecting and shows the selection bar at the bottom.
        if (control.selecting.active) SelectionBar(theme, control.selecting, overlays)
        else CommandBar(theme, control.scope, control.model.list.state.scopes, control.search, control, filtered = control.filtered())
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SearchEffects(control: InboxControl, active: State<Boolean>) {
    val search = control.search
    LaunchedEffect(search) { search.run() }
    LaunchedEffect(search) { search.askMachines() }
    BackHandler(enabled = active.value) { control.closeSearch() }
    // Back first hides the keyboard; with nothing typed there is nothing left to look at.
    val keyboard = WindowInsets.isImeVisible
    val seen = remember { booleanArrayOf(false) }
    LaunchedEffect(keyboard) {
        if (seen[0] && !keyboard && search.typed.text.isEmpty()) control.closeSearch()
        seen[0] = seen[0] || keyboard
    }
}

/** Back ends the selection; so does another screen coming over the list. Rows that leave the list leave the selection. */
@Composable
private fun SelectionEffects(control: InboxControl, list: InboxListState, active: State<Boolean>) {
    val selecting = control.selecting
    BackHandler(enabled = active.value && selecting.active) { selecting.cancel() }
    LaunchedEffect(active.value) { if (!active.value) selecting.cancel() }
    LaunchedEffect(selecting) {
        snapshotFlow { if (selecting.active) list.items else null }.collect { items ->
            if (items != null) selecting.prune(items.flatMap { it.threads }.map { it.key })
        }
    }
}

@Composable
private fun TickWhileActive(ticker: Ticker, active: State<Boolean>) {
    if (active.value) LaunchedEffect(ticker) { ticker.run() }
}

@Composable
private fun rowContext(theme: Theme, list: InboxListState, control: InboxControl, active: State<Boolean>, picking: Boolean): RowContext {
    val density = LocalDensity.current
    val res = LocalResources.current
    val width = paneWidth()
    val compact = RowChoices.compact
    val layout = RowChoices.layout
    val style = remember(density, width, res, compact, picking, layout) { RowStyle(res, density, width, compact, picking, layout) }
    val shapes = remember(style) { RowShapes(style) }
    val ticker = remember { Ticker() }
    val open = remember { OpenRow() }
    val machines = machines(list.state.environments)
    if (picking) LaunchedEffect(Unit) { open.close() }
    return remember(theme, style, machines, picking) {
        RowContext(RowPainter(theme, style), shapes, ticker, control.actions, machines, active, open, if (picking) control.selecting else null) {
            // Only once a thread group is drawn: most lists have none.
            val narrow = style.grouped(res)
            GroupedRows(RowPainter(theme, narrow), RowShapes(narrow), (style.width - narrow.width).toFloat())
        }
    }
}

/** Only what rows show: another latency is no reason to draw them again. */
private fun machines(all: List<InboxEnvironment>): Map<String, Machine> = all.associate { it.id to Machine(it.name, it.tint, it.link.online, it.link.live, it.kind) }

/** The room of the bar at rest: the list ends above it. */
@Composable
private fun Modifier.bandRoom(): Modifier {
    val bars = WindowInsets.navigationBars
    return layout { m, c ->
        val h = 64.dp.roundToPx() + maxOf(bars.getBottom(this), 12.dp.roundToPx())
        val p = m.measure(Constraints.fixed(c.maxWidth, h))
        layout(c.maxWidth, h) { p.place(0, 0) }
    }
}

/** Below the bar: the gesture bar or 12 dp, or the keyboard and 12 dp. Read in layout, so no keyboard frame composes. */
@Composable
private fun Modifier.bandInsets(): Modifier {
    val bars = WindowInsets.navigationBars
    val ime = WindowInsets.ime
    return layout { m, c ->
        val edge = 12.dp.roundToPx()
        val keyboard = ime.getBottom(this)
        val below = maxOf(bars.getBottom(this), edge, if (keyboard > 0) keyboard + edge else 0)
        val p = m.measure(c)
        layout(p.width, p.height + below) { p.place(0, 0) }
    }
}
