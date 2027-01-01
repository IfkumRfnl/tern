package dev.terncode.feature.inbox.list

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.HeaderPlace
import dev.terncode.design.components.SectionHeader
import dev.terncode.design.components.Text
import dev.terncode.design.icons.Icon
import dev.terncode.feature.inbox.model.HomeEmpty
import dev.terncode.design.icons.Icons
import dev.terncode.design.icons.Tern
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Motion
import dev.terncode.design.tokens.Space
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.feature.inbox.model.Bucket

@Composable
internal fun ListHeader(theme: Theme, item: InboxItem.Header, modifier: Modifier) {
    // A screen reader hears when something new waits for an answer.
    val spoken = if (item.bucket == Bucket.NeedsYou) {
        Modifier.semantics {
            liveRegion = LiveRegionMode.Polite
            contentDescription = "${item.text}, ${item.count}"
        }
    } else {
        Modifier
    }
    val place = if (item.top) HeaderPlace.ListTop else HeaderPlace.List
    SectionHeader(theme, item.text, modifier.fillMaxWidth().then(spoken), item.count?.toString(), place)
}

/** `.fold`: a section that is shut until it is tapped. */
@Composable
internal fun FoldRow(theme: Theme, item: InboxItem.Fold, modifier: Modifier, onClick: () -> Unit) {
    val turn = remember { Animatable(if (item.open) 1f else 0f) }
    LaunchedEffect(item.open) {
        val to = if (item.open) 1f else 0f
        if (turn.value != to) turn.animateTo(to, tween(Motion.FADE_MS, easing = Motion.ease))
    }
    val name = when (item.bucket) {
        Bucket.Working -> "Working"
        Bucket.Snoozed -> "Snoozed"
        else -> "Settled"
    }
    Row(
        modifier
            .padding(top = if (item.gap) 12.dp else 0.dp)
            .tap(theme, onClick = onClick)
            .semantics(mergeDescendants = true) { stateDescription = if (item.open) "Expanded" else "Collapsed" }
            // No rule above it: T3's shelf headers ("Working  6 ⌄") stand on space alone (ThreadListV2ShelfHeader).
            .fillMaxWidth()
            .defaultMinSize(minHeight = Space.touch)
            .padding(horizontal = 16.dp),
        Arrangement.spacedBy(8.dp),
        Alignment.CenterVertically,
    ) {
        Text(name, Type.labelL, theme.text.secondary, maxLines = 1)
        Text(item.count.toString(), Type.labelL, theme.text.tertiary, Modifier.weight(1f), maxLines = 1)
        Icon(Icons.ChevronDown, theme.text.tertiary, Modifier.graphicsLayer { rotationZ = 180f * turn.value }, size = 18.dp)
    }
}

@Composable
internal fun LoadOlder(theme: Theme, more: Int, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier.tap(theme, onClick = onClick).fillMaxWidth().defaultMinSize(minHeight = Space.touch),
        Alignment.Center,
    ) { Text("Show $more more", Type.labelL, theme.accent.text, maxLines = 1) }
}

/** `.empty`: nothing waits, nothing runs, nothing is recent; or why there is nothing yet (T3 `deriveHomeEmptyState`). */
@Composable
internal fun EmptyInbox(theme: Theme, modifier: Modifier, empty: HomeEmpty, onAdd: () -> Unit) {
    Column(
        modifier.fillMaxWidth().padding(start = 16.dp, top = 96.dp, end = 16.dp, bottom = 72.dp),
        Arrangement.spacedBy(4.dp),
        Alignment.CenterHorizontally,
    ) {
        Column(
            Modifier.semantics(mergeDescendants = true) { if (empty.loading) liveRegion = LiveRegionMode.Polite },
            Arrangement.spacedBy(4.dp),
            Alignment.CenterHorizontally,
        ) {
            // Nothing to do is a fine time to fly. It sits while there is no machine.
            Tern(theme.accent.text, Modifier.padding(bottom = 12.dp), 44.dp, flying = !empty.addMachine, glides = !empty.loading, stroke = 1.2.dp)
            Text(empty.title, Type.titleM, theme.text.secondary)
            Text(empty.detail, Type.labelM.copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center), theme.text.tertiary)
        }
        if (empty.addMachine) {
            Box(Modifier.padding(top = 12.dp).tap(theme, onClick = onAdd).defaultMinSize(minHeight = Space.touch).padding(horizontal = 16.dp), Alignment.Center) {
                Text("Add environment", Type.labelL, theme.accent.text, maxLines = 1)
            }
        }
    }
}
