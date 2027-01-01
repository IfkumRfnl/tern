package dev.terncode.feature.inbox

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import dev.terncode.design.icons.BrandIcon
import dev.terncode.design.icons.Brands
import dev.terncode.design.tokens.tabular
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import dev.terncode.design.components.EnvDot
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.icons.Tern
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Space
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.design.tokens.edge
import dev.terncode.design.tokens.hairline
import dev.terncode.feature.inbox.model.InboxEnvironment
import dev.terncode.feature.inbox.model.Scope
import dev.terncode.feature.inbox.model.UsageChip
import dev.terncode.feature.inbox.row.RowChoices
import dev.terncode.feature.inbox.row.tint

/** From here on the dots go below the title, so nothing in the header is cut. */
private const val HUGE_TEXT = 1.5f

internal fun headerHeight(fontScale: Float): Dp = if (fontScale >= HUGE_TEXT) 76.dp else 56.dp

private val PillPress = PressLook(radius = 16.dp)
private val ChipPress = PressLook(radius = 18.dp)

/** `.ihead`: machines on the left, the tightest limit and settings on the right. [working]: a thread is at work, and the tern flies. [line] is read in draw. */
@Composable
internal fun InboxHeader(
    theme: Theme,
    scope: Scope,
    environments: List<InboxEnvironment>,
    usage: List<UsageChip>,
    syncing: Boolean,
    working: Boolean,
    line: () -> Boolean,
    onEnvironments: () -> Unit,
    open: (InboxTarget) -> Unit,
) {
    // T3's header-border: not seen in the dark.
    val edge = theme.edge
    val scale = LocalDensity.current.fontScale
    Layout(
        {
            MachinesPill(theme, scope, environments, syncing, working, scale, onEnvironments)
            // Every agent's meter with its figure, or as rings: the header takes the one the title leaves room for.
            Box { if (usage.isNotEmpty()) UsageMeters(theme, usage, figures = scale < HUGE_TEXT) { open(InboxTarget.Usage) } }
            Box { if (usage.isNotEmpty()) UsageMeters(theme, usage, figures = false) { open(InboxTarget.Usage) } }
            IconButton(theme, Icons.Gear, "Settings", size = 22.dp) { open(InboxTarget.Settings) }
        },
        Modifier
            .fillMaxWidth()
            .height(headerHeight(scale))
            .drawWithContent {
                drawContent()
                val h = hairline()
                if (edge.alpha > 0f && line()) drawRect(edge, Offset(0f, size.height - h), Size(size.width, h))
            }
            .padding(start = 8.dp, end = 4.dp),
    ) { parts, c ->
        val loose = c.copy(minWidth = 0, minHeight = 0)
        val end = parts[3].measure(loose)
        val room = c.maxWidth - end.width
        val full = parts[1].measure(loose)
        // The title is never cut for the meters: they drop their figures first.
        val chip = if (parts[0].maxIntrinsicWidth(c.maxHeight) + full.width <= room) full else parts[2].measure(loose)
        val pill = parts[0].measure(loose.copy(maxWidth = (room - chip.width).coerceAtLeast(0)))
        layout(c.maxWidth, c.maxHeight) {
            pill.placeRelative(0, (c.maxHeight - pill.height) / 2)
            chip.placeRelative(room - chip.width, (c.maxHeight - chip.height) / 2)
            end.placeRelative(room, (c.maxHeight - end.height) / 2)
        }
    }
}

@Composable
private fun MachinesPill(
    theme: Theme,
    scope: Scope,
    environments: List<InboxEnvironment>,
    syncing: Boolean,
    working: Boolean,
    scale: Float,
    onClick: () -> Unit,
) {
    // One that is switched off is not missing.
    val on = environments.filter { it.isOn }
    val online = on.count { it.link.online }
    // T3 #51161: while rows check in, the title says so, in the accent; the tern flies for it, not a sync mark.
    val checking = syncing && scope == Scope.Threads
    // It greets whoever opens the app or comes back to it, and whoever taps it.
    var hello by remember { mutableIntStateOf(0) }
    LifecycleStartEffect(Unit) {
        hello++
        onStopOrDispose { }
    }
    Row(
        Modifier
            .tap(theme, PillPress) {
                hello++
                onClick()
            }
            .semantics { contentDescription = "Environments, $online of ${on.size} connected" }
            .defaultMinSize(minHeight = Space.touch)
            .padding(horizontal = 8.dp),
        Arrangement.spacedBy(8.dp),
        Alignment.CenterVertically,
    ) {
        if (scope == Scope.Threads) Tern(theme.accent.text, size = 22.dp, flying = checking || working, glides = !checking, hello = hello, stroke = 1.7.dp)
        val title = if (checking) SYNCING else if (scope == Scope.Threads) "Tern Code" else scope.label
        val color = if (checking) theme.accent.text else theme.text.primary
        if (scale >= HUGE_TEXT) {
            Column(Modifier.weight(1f, fill = false)) {
                Title(theme, title, color = color)
                Dots(theme, on, Modifier.padding(top = 4.dp))
            }
        } else {
            Title(theme, title, Modifier.weight(1f, fill = false), color)
            Dots(theme, on, Modifier.padding(start = 4.dp))
        }
    }
}

@Composable
private fun Title(theme: Theme, text: String, modifier: Modifier = Modifier, color: Color = theme.text.primary) {
    Text(text, Type.titleM, color, modifier.semantics { heading() }, maxLines = 1)
}

/** T3's words (`workspace.ts` workspaceConnectionStatusPresentation). */
private const val SYNCING = "Syncing threads..."


@Composable
private fun Dots(theme: Theme, environments: List<InboxEnvironment>, modifier: Modifier) {
    Row(modifier, Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
        for (e in environments) EnvDot(theme, theme.tint(e.tint), online = e.link.online)
    }
}

/**
 * `.usechip`: the fullest limit of every kind of agent, its mark and how much is left, or used, as Settings has it; [figures] false draws each as a
 * ring around its mark. One button to the usage page. Allocates nothing per frame: the rings are drawn, not composed.
 */
@Composable
private fun UsageMeters(theme: Theme, usage: List<UsageChip>, figures: Boolean, onClick: () -> Unit) {
    val used = RowChoices.limitsUsed
    Row(
        Modifier
            .tap(theme, ChipPress, onClick = onClick)
            .clearAndSetSemantics { contentDescription = "Usage. " + usage.joinToString(". ") { "${it.spoken}, ${shown(it, used)} percent ${if (used) "used" else "left"}" } }
            .surface(if (theme.dark) theme.bg.raised else Color.Transparent, theme.edge, 18.dp)
            .defaultMinSize(minHeight = 36.dp)
            .padding(horizontal = if (figures) 12.dp else 7.dp),
        Arrangement.spacedBy(if (figures) 12.dp else 4.dp),
        Alignment.CenterVertically,
    ) {
        for (u in usage) {
            val brand = Brands.of(u.driver)
            if (figures) {
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                    BrandIcon(theme, brand, size = 14.dp)
                    Text("${shown(u, used)}%", Type.labelM.tabular(), fullness(theme, u.percent, theme.text.primary), maxLines = 1)
                }
            } else {
                Box(Modifier.size(24.dp).drawBehind { ring(theme, shown(u, used), u.percent) }, Alignment.Center) { BrandIcon(theme, brand, size = 12.dp) }
            }
        }
    }
}

private fun shown(u: UsageChip, used: Boolean) = if (used) u.percent else (100 - u.percent).coerceAtLeast(0)

/** Calm until a limit is close: amber from 80, red from 95. */
private fun fullness(theme: Theme, percent: Int, calm: Color): Color = when {
    percent >= 95 -> theme.status.danger
    percent >= 80 -> theme.status.warning
    else -> calm
}

/** [part] of the ring is filled, in the colour of what is [used]. */
private fun DrawScope.ring(theme: Theme, part: Int, used: Int) {
    val w = 2.dp.toPx()
    val inset = w / 2
    val box = Size(size.width - w, size.height - w)
    drawArc(theme.stroke.strong, 0f, 360f, false, Offset(inset, inset), box, style = Stroke(w))
    val filled = part.coerceIn(0, 100) / 100f
    if (filled > 0f) drawArc(fullness(theme, used, theme.text.secondary), -90f, 360f * filled, false, Offset(inset, inset), box, style = Stroke(w, cap = StrokeCap.Round))
}
