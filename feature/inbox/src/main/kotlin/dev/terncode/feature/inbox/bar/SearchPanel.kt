package dev.terncode.feature.inbox.bar

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Avatar
import dev.terncode.design.components.Chip
import dev.terncode.design.components.ChipTone
import dev.terncode.design.components.EnvDot
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.project.ProjectBadge
import dev.terncode.design.tokens.Motion
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.feature.inbox.model.InboxState
import dev.terncode.feature.inbox.row.RowContext
import dev.terncode.feature.inbox.row.tint
import dev.terncode.feature.inbox.search.SearchFilter
import dev.terncode.feature.inbox.search.SearchResult

/** `.spanel`: results that grow upward from the field, filters in between. It comes over the list, and goes from over it as it was. */
@Composable
internal fun SearchPanel(state: InboxState, search: SearchState, ctx: RowContext, onPick: (SearchResult) -> Unit, modifier: Modifier) {
    val shown = remember { Animatable(0f) }
    LaunchedEffect(search.open) { shown.animateTo(if (search.open) 1f else 0f, tween(Motion.FADE_MS, easing = Motion.ease)) }
    val isThere by remember { derivedStateOf { search.open || shown.value > 0f } }
    if (!isThere) return
    // While it goes it stays as it was: the words are gone from the field by then.
    val isUntyped = search.typed.text.isEmpty()
    val last = remember { booleanArrayOf(true) }
    SideEffect { if (search.open) last[0] = isUntyped }
    Column(
        modifier
            .fillMaxSize()
            .graphicsLayer { alpha = shown.value }
            .surface(ctx.theme.bg.base)
            // The list under it gets no touches.
            .then(if (search.open) Modifier.pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } } else Modifier)
            .graphicsLayer { if (search.open) translationY = (1f - shown.value) * 12.dp.toPx() },
    ) {
        Box(Modifier.weight(1f).fillMaxWidth(), Alignment.BottomCenter) { Results(search, ctx, messageSearch(state, search), onPick) }
        if ((if (search.open) isUntyped else last[0]) && search.recent.isNotEmpty()) Recent(ctx.theme, search)
        Filters(ctx.theme, state, search)
    }
}

private val ResultPadding = PaddingValues(vertical = 8.dp)

@Composable
private fun Results(search: SearchState, ctx: RowContext, asking: Asking, onPick: (SearchResult) -> Unit) {
    val found = search.found
    if (found.results.isEmpty()) {
        Text(
            when (asking) {
                Asking.Pending -> "Searching…"
                Asking.Failed -> "Couldn't search messages"
                Asking.Done -> "Nothing matches “${search.typed.text}”"
            },
            Type.labelL,
            ctx.theme.text.tertiary,
            Modifier.padding(horizontal = 16.dp, vertical = 24.dp).semantics { liveRegion = LiveRegionMode.Polite },
        )
        return
    }
    val scroll = rememberLazyListState()
    // Another query starts at its best match, in the frame that shows it.
    val shown = remember { arrayOf(found.query) }
    SideEffect {
        if (shown[0] != found.query) scroll.requestScrollToItem(0)
        shown[0] = found.query
    }
    LazyColumn(Modifier.fillMaxSize(), scroll, ResultPadding, reverseLayout = true) {
        items(found.results.size, key = { found.results[it].key }, contentType = { 0 }) { i ->
            val result = found.results[i]
            ResultRow(result, best = i == 0 && found.query.isNotEmpty(), ctx) { onPick(result) }
        }
        // Matches of slower machines may still come above.
        if (asking == Asking.Pending) item(key = "asking", contentType = 1) {
            Text("Searching messages…", Type.labelM, ctx.theme.text.tertiary, Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
        }
    }
}

/** Where the machines' message search is for what is typed (T3 CommandPalette's empty and footer lines). */
internal enum class Asking { Pending, Failed, Done }

internal fun messageSearch(state: InboxState, search: SearchState): Asking {
    val q = search.typed.text.toString().trim()
    // Only a query of three letters or more goes to the machines (SearchState.askMachines).
    if (q.length <= 2 || q.startsWith(">")) return Asking.Done
    val hits = state.messageHits?.takeIf { it.query == q } ?: return Asking.Pending
    return when {
        hits.pending -> Asking.Pending
        hits.failed -> Asking.Failed
        else -> Asking.Done
    }
}

/** Machines that answer and the first projects. Tapping one narrows the results, tapping it again does not. */
@Composable
private fun Filters(theme: Theme, state: InboxState, search: SearchState) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp),
        Arrangement.spacedBy(8.dp),
    ) {
        for (e in state.environments) if (e.link.online) {
            val f = SearchFilter(environmentId = e.id)
            FilterChip(theme, search, f, e.name, 13.dp) { EnvDot(theme, theme.tint(e.tint)) }
        }
        for (p in state.projects.take(PROJECT_CHIPS)) {
            val f = SearchFilter(projectId = p.id)
            FilterChip(theme, search, f, p.name, 7.dp) { ProjectBadge(p.badge, 24.dp, ink = theme.text.primary) }
        }
    }
}

private const val PROJECT_CHIPS = 5

/** T3's "Recent searches" with "Clear search history": a tap types one again. */
@Composable
private fun Recent(theme: Theme, search: SearchState) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp)
            .semantics { contentDescription = "Recent searches" },
        Arrangement.spacedBy(8.dp),
        Alignment.CenterVertically,
    ) {
        for (q in search.recent) Chip(theme, q) { search.reuse(q) }
        Chip(theme, "Clear search history", tone = ChipTone.Plain) { search.clearHistory() }
    }
}

@Composable
private fun FilterChip(
    theme: Theme,
    search: SearchState,
    filter: SearchFilter,
    text: String,
    start: Dp,
    lead: @Composable () -> Unit,
) {
    val on = search.filter == filter
    Chip(
        theme,
        text,
        Modifier.semantics { selected = on },
        tone = if (on) ChipTone.Accent else ChipTone.Plain,
        start = start,
        lead = lead,
    ) { search.toggle(filter) }
}
