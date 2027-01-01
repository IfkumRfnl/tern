package dev.terncode.feature.thread.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Anchor
import dev.terncode.design.overlay.MenuItem
import dev.terncode.design.overlay.MenuPlace
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.overlay.anchor
import dev.terncode.design.page.ask
import dev.terncode.design.page.confirm
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Motion
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.design.tokens.edge
import dev.terncode.feature.thread.ThreadModel
import dev.terncode.feature.thread.model.AssistantQuotes
import dev.terncode.feature.thread.model.ModelMentions
import dev.terncode.feature.thread.model.oneLine
import dev.terncode.feature.thread.view.Queued
import dev.terncode.feature.thread.view.ThreadAction
import kotlin.math.roundToInt


/** Stop for the run that goes on. [busy]: asked to stop and not yet stopped. */
class RunStop(val busy: Boolean, val stop: () -> Unit)

/**
 * Stop for the composer's Send while a run goes on, null while none does. T3 #45111: the first Stop of a run asks; later
 * taps on the same run stop at once.
 */
@Composable
fun runStop(model: ThreadModel, overlays: Overlays): RunStop? {
    model.run ?: return null
    val dock = model.source.frame.collectAsState().value.dock
    return RunStop(dock.stop != null) {
        val asks = dock.stopAsks
        if (asks == null) model.send(ThreadAction.Stop) else overlays.confirm("Stop agent?", "Stop $asks?", "Stop") { model.send(ThreadAction.Stop) }
    }
}

/** `.qchips`: the messages that wait for the run to end. A thread that stopped goes on from the composer's own button; only a queue that is held says so here. */
@Composable
fun QueueChips(theme: Theme, model: ThreadModel, overlays: Overlays, edit: (Queued, (String, List<String>?) -> Unit) -> Boolean = { _, _ -> false }, modelName: (String, String) -> String? = { _, _ -> null }) {
    val queue = model.queue
    val dock = model.source.frame.collectAsState().value.dock
    val resume = dock.resume?.takeIf { it.isQueue }
    val isEmpty = queue.isEmpty() && resume == null
    var hadSome by remember(model) { mutableStateOf(false) }
    if (isEmpty && !hadSome) return
    SideEffect { hadSome = true }
    Column(Modifier.fillMaxWidth().unfolds(startsFolded = model.isSettled).then(if (isEmpty) Modifier else Modifier.padding(bottom = 6.dp))) {
        // One order at a time: while a message is on its way the others cannot be moved past it.
        val moves = queue.size > 1 && dock.queue.isEmpty()
        queue.forEachIndexed { i, q ->
            QueueChip(theme, q, dock.queue[q.id] ?: if (model.isOnItsWay(q.id)) "" else null, dock.canSend && q.id !in dock.ownTurn, model, overlays, edit, modelName, if (moves) QueuePlace(i, queue.size) else null)
        }
        if (resume != null) Row(Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp).padding(start = 15.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(resume.words, Type.labelM, theme.text.secondary, Modifier.weight(1f), maxLines = 1)
            Button(theme, if (resume.busy) "Asking…" else resume.button, kind = ButtonKind.Secondary, small = true, enabled = !resume.busy) { model.send(ThreadAction.Resume) }
        }
    }
}

@Composable
private fun QueueChip(theme: Theme, q: Queued, mark: String?, canSend: Boolean, model: ThreadModel, overlays: Overlays, edit: (Queued, (String, List<String>?) -> Unit) -> Boolean, modelName: (String, String) -> String?, place: QueuePlace?) {
    Row(
        Modifier.padding(top = 6.dp).fillMaxWidth().surface(theme.bg.raised, theme.edge, Radius.input)
            .defaultMinSize(minHeight = 48.dp).padding(start = if (place != null) 0.dp else 15.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (place != null) QueueHandle(theme, place, overlays) { up -> model.send(ThreadAction.MoveQueued(q, up)) }
        else Icon(Icons.Queue, theme.text.secondary, size = 16.dp)
        val words = remember(q) { if (ModelMentions.may(q.whole)) oneLine(ModelMentions.plain(AssistantQuotes.plain(q.whole), modelName)) else q.text }
        Text(words, Type.ui(14f, 20f, 400), theme.text.primary, Modifier.weight(1f).padding(start = if (place != null) 0.dp else 8.dp), maxLines = 1)
        if (mark != null) {
            Text(mark, Type.labelM, theme.text.tertiary, Modifier.padding(horizontal = 12.dp).semantics { liveRegion = LiveRegionMode.Polite }, maxLines = 1)
            return@Row
        }
        if (canSend) IconButton(theme, Icons.ArrowUp, "Send now", size = 18.dp) { model.send(ThreadAction.SendQueued(q)) }
        // In place, as T3 edits it: the message keeps its place in the queue.
        IconButton(theme, Icons.Pencil, "Edit queued message", size = 18.dp) {
            val save = { words: String, kept: List<String>? -> if (words.isNotBlank() && (words != q.whole || kept != null)) model.send(ThreadAction.ReviseQueued(q, words, kept)) }
            if (!edit(q, save)) overlays.ask("Edit queued message", "Message", "Save", start = q.whole, long = true) { save(it, null) }
        }
        IconButton(theme, Icons.Close, "Remove queued message", Modifier.offset(x = (-4).dp), size = 18.dp) { model.send(ThreadAction.RemoveQueued(q)) }
    }
}

/** It grows from the bottom and shrinks to it, so that what stands above is moved and never thrown. */
@Composable
private fun Modifier.unfolds(startsFolded: Boolean): Modifier {
    val shown = remember { Animatable(if (startsFolded) 0f else -1f) }
    var target by remember { mutableIntStateOf(-1) }
    LaunchedEffect(target) {
        if (target < 0) return@LaunchedEffect
        if (shown.value < 0f) shown.snapTo(target.toFloat()) else shown.animateTo(target.toFloat(), tween(Motion.NAV_MS, easing = Motion.ease))
    }
    return clipToBounds().layout { m, c ->
        val p = m.measure(c)
        if (target != p.height) target = p.height
        val height = if (shown.value < 0f) p.height else shown.value.roundToInt()
        layout(p.width, height) { p.place(0, height - p.height) }
    }
}

/** Where a message stands among those that wait. */
internal class QueuePlace(val index: Int, val count: Int)

/** T3's "Move up" and "Move down" of a queued message, from the mark at its start (ThreadQueueControl.tsx). */
@Composable
private fun QueueHandle(theme: Theme, place: QueuePlace, overlays: Overlays, move: (up: Boolean) -> Unit) {
    val at = remember { Anchor() }
    IconButton(theme, Icons.Queue, "Move queued message, ${place.index + 1} of ${place.count}", Modifier.anchor(at), size = 16.dp) {
        val items = buildList {
            if (place.index > 0) add(MenuItem.Action("Move up", Icons.ArrowUp) { move(true) })
            if (place.index < place.count - 1) add(MenuItem.Action("Move down", Icons.ArrowDown) { move(false) })
        }
        overlays.openMenu(at.bounds(), items, MenuPlace(up = true))
    }
}

private val JumpPress = PressLook(radius = 22.dp)

/** `.jump`: back to the latest, with the number of entries that came meanwhile. */
@Composable
internal fun JumpButton(theme: Theme, missed: Int, modifier: Modifier, onClick: () -> Unit) {
    Row(
        modifier.tap(theme, JumpPress, onClick = onClick)
            .surface(theme.bg.overlay, theme.stroke.strong, 22.dp)
            .semantics { contentDescription = if (missed > 0) "Jump to latest, $missed new" else "Jump to latest" }
            .defaultMinSize(44.dp, 44.dp)
            .padding(start = if (missed > 0) 12.dp else 13.dp, end = if (missed > 0) 15.dp else 13.dp),
        Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
        Alignment.CenterVertically,
    ) {
        Icon(Icons.ArrowDown, theme.text.primary, size = 18.dp)
        if (missed > 0) Text(missed.toString(), Type.labelM, theme.text.primary, maxLines = 1)
    }
}
