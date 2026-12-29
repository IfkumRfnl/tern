package dev.terncode.feature.inbox.bar

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.IconShape
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Anchor
import dev.terncode.design.overlay.anchor
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.bar
import dev.terncode.design.tokens.edge
import dev.terncode.design.tokens.hairline
import dev.terncode.feature.inbox.model.Scope
import kotlin.math.abs

internal fun Scope.icon(): IconShape = when (this) {
    Scope.Threads -> Icons.Threads
    Scope.PullRequests -> Icons.PullRequest
    Scope.Issues -> Icons.Issue
    Scope.Workflows -> Icons.Workflow
}

/** What the bar reports. [scopes] gets where the scope control is. */
internal interface BarHandler {
    fun nextScope()
    fun scopes(at: Rect)
    /** T3's filter menu, from where its button is. */
    fun filter(at: Rect)
    fun newThread()
    fun search()
    fun closeSearch()
    fun go()
}

private val CellPress = PressLook(radius = 20.dp, alpha = 0.08f)
private val NewPress = PressLook(radius = 20.dp)

/** `.cmd`: scope, search, filter, new thread; the search field alone while it is open. [filtered]: the list shows a part. */
@Composable
internal fun CommandBar(
    theme: Theme,
    scope: Scope,
    scopes: List<Scope>,
    search: SearchState,
    handler: BarHandler,
    modifier: Modifier = Modifier,
    filtered: Boolean = false,
) {
    val open = search.open
    val anchor = remember { Anchor() }
    Row(
        modifier
            .fillMaxWidth()
            .height(56.dp)
            .surface(theme.bar, if (open && !theme.dark) theme.stroke.strong else theme.edge, Radius.bar)
            .barSwipe(enabled = !open) { handler.scopes(anchor.bounds()) }
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (!open) ScopeButton(theme, scope, scopes, anchor, handler)
        SearchField(theme, search, handler, Modifier.weight(1f))
        if (open) {
            IconButton(theme, Icons.Close, "Close search") { handler.closeSearch() }
        } else {
            // T3 keeps its filter next to search; filtered, it is in the accent with a dot, so a short list says why.
            if (scope == Scope.Threads) FilterButton(theme, filtered, handler)
            Box(
                Modifier
                    .tap(theme, NewPress) { handler.newThread() }
                    .semantics { contentDescription = "New thread" }
                    .size(48.dp)
                    .surface(theme.accent.fill, radius = 20.dp),
                Alignment.Center,
            ) { Icon(Icons.Compose, theme.accent.onFill, size = 22.dp) }
        }
    }
}

@Composable
private fun FilterButton(theme: Theme, filtered: Boolean, handler: BarHandler) {
    val anchor = remember { Anchor() }
    val dot = theme.accent.text
    IconButton(
        theme, Icons.Funnel, if (filtered) "Filter threads, filtered" else "Filter threads",
        Modifier.anchor(anchor).drawWithContent {
            drawContent()
            if (filtered) drawCircle(dot, 3.dp.toPx(), Offset(size.width / 2 + 9.dp.toPx(), size.height / 2 - 9.dp.toPx()))
        },
        size = 20.dp, color = if (filtered) theme.accent.text else theme.text.secondary,
    ) { handler.filter(anchor.bounds()) }
}

@Composable
private fun ScopeButton(theme: Theme, scope: Scope, scopes: List<Scope>, anchor: Anchor, handler: BarHandler) {
    Column(
        Modifier
            .anchor(anchor)
            .tap(theme, CellPress, label = "Next scope", onLongClick = { handler.scopes(anchor.bounds()) }) { handler.nextScope() }
            .semantics { contentDescription = "Scope: ${scope.label}" }
            .size(56.dp, 48.dp),
        Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
        Alignment.CenterHorizontally,
    ) {
        Icon(scope.icon(), theme.text.primary, size = 22.dp)
        ScopeDots(theme, scope, scopes)
    }
}

@Composable
private fun ScopeDots(theme: Theme, scope: Scope, scopes: List<Scope>) {
    if (scopes.size < 2) return
    val on = theme.accent.text
    val off = theme.stroke.strong
    val at = scopes.indexOf(scope)
    Spacer(
        Modifier.width((scopes.size * 6 - 3).dp).height(3.dp).drawBehind {
            val r = 1.5.dp.toPx()
            for (i in scopes.indices) drawCircle(if (i == at) on else off, r, Offset(i * 6.dp.toPx() + r, r))
        },
    )
}

/** A finger that travels sideways over the bar opens all scopes. It only watches until then. */
private fun Modifier.barSwipe(enabled: Boolean, onSwipe: () -> Unit): Modifier = if (!enabled) this else pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        while (true) {
            val c = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id }
            if (c == null || !c.pressed) return@awaitEachGesture
            val d = c.position - down.position
            if (abs(d.y) >= 24.dp.toPx()) return@awaitEachGesture
            if (abs(d.x) > 40.dp.toPx()) {
                // What the finger started on is not tapped when it lifts.
                c.consume()
                onSwipe()
                break
            }
        }
        while (true) {
            val e = awaitPointerEvent(PointerEventPass.Initial)
            e.changes.forEach { it.consume() }
            if (e.changes.none { it.pressed }) break
        }
    }
}

/** The line between the scope control and the field, 24 dp high. */
internal fun Modifier.fieldEdge(color: Color): Modifier = drawBehind {
    val w = hairline()
    val h = 24.dp.toPx()
    drawRect(color, Offset(2.dp.toPx(), (size.height - h) / 2), Size(w, h))
}.fillMaxHeight()
