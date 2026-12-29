package dev.terncode.feature.thread.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.icons.AccountBadge
import dev.terncode.design.icons.AccountIcon
import dev.terncode.design.icons.Brands
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Space
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.design.tokens.edge
import dev.terncode.design.tokens.tabular
import dev.terncode.feature.thread.model.AgentBlock
import dev.terncode.feature.thread.model.AgentCard
import dev.terncode.feature.thread.model.AgentTone
import dev.terncode.feature.thread.model.liveElapsed
import dev.terncode.feature.thread.model.liveTick
import kotlinx.coroutines.delay

private val AgentPress = PressLook(radius = Radius.card)
private val DOT = 8.dp
private val GAP = 8.dp

/**
 * A helper the agent started, as T3's `SubagentRow`: a dot of how it stands, its title, "· Completed on Desktop" and how
 * long it took, or a clock while it works, on one line; the maker's mark and the model under it; then the start of what
 * it said last. A tap opens its thread.
 */
@Composable
internal fun AgentItem(theme: Theme, cell: BlockCell, actions: ItemActions) {
    val b = cell.block as? AgentBlock ?: return
    if (b.others.isNotEmpty()) return AgentGroup(theme, b, actions)
    AgentCardView(theme, b.agent, actions, Modifier.padding(start = Space.gutter, top = b.top.dp, end = Space.gutter))
}

@Composable
internal fun AgentCardView(theme: Theme, c: AgentCard, actions: ItemActions, modifier: Modifier = Modifier) {
    val tone = inkOf(theme, c.tone)
    val dot = dotOf(theme, c.tone)
    val open = c.link != null
    Column(
        modifier.fillMaxWidth()
            .surface(theme.bg.raised, theme.edge, Radius.card)
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(Radius.card))
            .then(if (open) Modifier.tap(theme, AgentPress, label = "Open ${c.title}") { actions.openAgent(c) } else Modifier)
            .semantics(mergeDescendants = true) { }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        Arrangement.spacedBy(3.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(GAP)) {
            Dot(dot)
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(c.title, Type.labelL, theme.text.primary, Modifier.weight(1f, fill = false), maxLines = 1)
                Text("·", Type.labelS, theme.text.tertiary)
                Text(c.status, Type.labelS, tone)
                c.runsOn?.let { Text("on $it", Type.labelS, theme.text.tertiary, Modifier.weight(1f, fill = false), maxLines = 1) }
            }
            if (c.since > 0L) Clock(theme, c.since) else c.took?.let { Text(it, Type.labelS, theme.text.tertiary) }
            if (open) Icon(Icons.ChevronRight, theme.text.tertiary, size = 14.dp)
        }
        val indent = Modifier.padding(start = DOT + GAP)
        c.model?.let { Row(indent, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Mark(theme, c)
            Text(it, Type.labelS, theme.text.secondary, maxLines = 1)
        } }
        c.detail?.let { Text(it, Type.labelM, theme.text.tertiary, indent, maxLines = 3) }
    }
}

/** The colour of the words of how it stands. */
internal fun inkOf(theme: Theme, tone: AgentTone): Color = when (tone) {
    AgentTone.Working -> theme.accent.text
    AgentTone.Completed -> theme.status.success
    AgentTone.Failed -> theme.status.dangerText
    AgentTone.Stopped -> theme.text.tertiary
}

internal fun dotOf(theme: Theme, tone: AgentTone): Color = when (tone) {
    AgentTone.Working -> theme.accent.base
    AgentTone.Failed -> theme.status.danger
    else -> inkOf(theme, tone)
}

/** Whose model it works with; a task elsewhere whose model is not known has the agents' mark, as T3's robot. */
@Composable
internal fun Mark(theme: Theme, c: AgentCard, ring: Color = theme.bg.raised) {
    if (c.driver.isEmpty() && c.modelId.isEmpty()) return Icon(Icons.Agents, theme.text.tertiary, size = 13.dp)
    AccountIcon(theme, Brands.of(c.driver, c.modelId), LocalAccounts.current(c), size = 13.dp, ring = ring, says = true)
}

/** The account an agent runs on, where its maker's mark alone does not tell (T3 `SubagentProviderMark`). */
internal val LocalAccounts = staticCompositionLocalOf<(AgentCard) -> AccountBadge?> { { null } }

/** How long it has worked, on the second (its first ten seconds on the tenth), as T3's card counts it; it stops with the window. */
@Composable
internal fun Clock(theme: Theme, since: Long) {
    val ahead = LocalClockAhead.current
    var now by remember { mutableLongStateOf(System.currentTimeMillis() + ahead) }
    LaunchedEffect(since, ahead) {
        while (true) {
            now = System.currentTimeMillis() + ahead
            delay(liveTick(now - since))
        }
    }
    Text(liveElapsed((now - since).coerceAtLeast(0L)), ClockType, theme.text.tertiary, maxLines = 1)
}

private val ClockType = Type.labelS.tabular()

@Composable
internal fun Dot(color: Color) {
    Box(Modifier.size(DOT).drawBehind { drawCircle(color) })
}
