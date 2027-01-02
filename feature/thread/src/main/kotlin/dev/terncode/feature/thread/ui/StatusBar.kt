// The kinds and their words follow T3 Code apps/mobile/src/features/threads/floating-working-control.tsx and
// ThreadDetailScreen.tsx (child-input, goal) at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.feature.thread.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.Text
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.IconShape
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.design.tokens.tabular
import dev.terncode.feature.thread.ThreadHost
import dev.terncode.feature.thread.ThreadModel
import dev.terncode.feature.thread.model.CaptainBar
import dev.terncode.feature.thread.model.GoalBar
import dev.terncode.feature.thread.model.GoalOrder
import dev.terncode.feature.thread.view.ThreadAction
import dev.terncode.markdown.Target
import dev.terncode.markdown.TargetKind

// Inside the composer's round ends.
private val Press = PressLook(radius = 20.dp, inset = 4.dp)
private val OrderPress = PressLook(radius = 12.dp, insetY = 6.dp)
private val Count = Type.labelM.tabular()

/** The width of the composer's own end controls: the marks stand over its plus and Send, the words over its words. */
private val END = 48.dp
private val ROW = 48.dp

/**
 * T3's floating status as the first row of the composer: a lost connection, a child thread that asks ("Subagent needs
 * input"), or the goal with Resume and Clear. One shape with the message, a hairline between them.
 */
@Composable
fun StatusBar(theme: Theme, model: ThreadModel, overlays: Overlays, host: ThreadHost) {
    val frame by model.source.frame.collectAsState()
    val bars = frame.bars
    if (bars.isEmpty) return
    val line = theme.stroke.subtle
    Row(
        Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }.drawBehind {
            val side = 16.dp.toPx()
            drawLine(line, Offset(side, size.height), Offset(size.width - side, size.height), 1.dp.toPx())
        },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val child = bars.child
        val goal = bars.goal
        val extension = bars.extension
        when {
            bars.connection != null -> Line(theme, Icons.Warning, theme.text.secondary, bars.connection, null, "Reconnect, ${bars.connection}", Icons.Refresh) { model.send(ThreadAction.Reconnect) }
            child != null -> Line(theme, Icons.Question, theme.accent.text, child.label, child.title, child.spoken, Icons.ChevronRight) { host.openMention(Target(TargetKind.THREAD, "t3-thread://v1/${child.threadId}", child.title)) }
            goal != null -> Goal(theme, goal, model, host.readOnly)
            bars.captain != null -> RunBy(theme, bars.captain, host)
            extension != null -> Line(theme, Icons.Info, theme.text.secondary, extension.label, null, extension.label, null) { overlays.toast(extension.whole) }
        }
    }
}

/** What it is and, quieter, of whom; the whole of it is the button. */
@Composable
private fun Line(theme: Theme, icon: IconShape, ink: Color, label: String, about: String?, spoken: String, end: IconShape?, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().defaultMinSize(minHeight = ROW)
            .tap(theme, Press, label = spoken, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = spoken },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Mark(icon, ink, 18.dp)
        Text(label, Type.labelL, theme.text.primary, if (about == null) Modifier.weight(1f) else Modifier, maxLines = if (about == null) 2 else 1)
        if (about != null) Text(about, Type.labelL, theme.text.tertiary, Modifier.padding(start = 8.dp).weight(1f), maxLines = 1)
        if (end != null) Mark(end, theme.text.tertiary, 14.dp) else Spacer(Modifier.width(16.dp))
    }
}

/** T3 `CaptainWorkerBar`: whose thread it is, the way out of it, and the way to ask its captain: what is written here goes to the thread. */
@Composable
private fun RunBy(theme: Theme, bar: CaptainBar, host: ThreadHost) = Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
    Column(Modifier.weight(1f).padding(vertical = 8.dp).semantics(mergeDescendants = true) { }) {
        Text(bar.title, CaptainName, theme.text.primary, maxLines = 1)
        Text("Runs this thread", Type.labelM, theme.text.secondary, maxLines = 1)
    }
    if (bar.canLeave && !host.readOnly) Box(Modifier.defaultMinSize(minHeight = ROW).tap(theme, OrderPress, label = "Remove from captain") { host.leaveCaptain(bar) }.padding(horizontal = 8.dp), Alignment.Center) {
        Text("Remove", Type.labelL, theme.text.secondary, maxLines = 1)
    }
    Button(theme, "Ask the captain", small = true) { host.openCaptain(bar) }
}

@Composable
private fun Mark(icon: IconShape, ink: Color, size: Dp) = Box(Modifier.width(END), Alignment.Center) { Icon(icon, ink, size = size) }

/** How the goal stands and the start of it, in one line; a tap opens the whole of it and what it used. Then its buttons. */
@Composable
private fun Goal(theme: Theme, bar: GoalBar, model: ThreadModel, readOnly: Boolean) {
    var whole by remember(bar.words.objective) { mutableStateOf(false) }
    val w = bar.words
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).defaultMinSize(minHeight = ROW).tap(theme, Press, label = if (whole) "Shorten the goal" else "Show the whole goal") { whole = !whole }
                    .semantics(mergeDescendants = true) { contentDescription = bar.spoken + (w.usage?.let { ", $it" } ?: "") },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Mark(Icons.Target, theme.accent.text, 18.dp)
                Text(w.title, Type.labelL, theme.text.primary, maxLines = 1)
                if (!whole) Text(w.objective, Type.labelL, theme.text.tertiary, Modifier.padding(start = 8.dp).weight(1f), maxLines = 1)
            }
            for (order in bar.orders) Box(
                Modifier.defaultMinSize(minWidth = 48.dp, minHeight = ROW)
                    .tap(theme, OrderPress, enabled = !readOnly, label = order.spoken) { model.send(ThreadAction.Goal(order)) }
                    .padding(horizontal = 8.dp),
                Alignment.Center,
            ) {
                Text(order.label, Type.labelL, if (readOnly) theme.text.tertiary else if (order == GoalOrder.Resume) theme.accent.text else theme.text.secondary, maxLines = 1)
            }
        }
        if (whole) Column(Modifier.padding(start = END, end = 16.dp, bottom = 12.dp), Arrangement.spacedBy(4.dp)) {
            Text(w.objective, Type.bodyM, theme.text.secondary, maxLines = 12)
            w.usage?.let { Text(it, Count, theme.text.tertiary, maxLines = 2) }
        }
    }
}

private val CaptainName = Type.labelL.copy(fontWeight = FontWeight.SemiBold)
