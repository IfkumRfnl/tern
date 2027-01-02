// The sheet follows T3 Code apps/mobile/src/features/threads/ThreadBackgroundWorkSheet.tsx at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.thread.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.HeaderPlace
import dev.terncode.design.components.SectionHeader
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.overlay.SheetHeader
import dev.terncode.design.overlay.sheetBottom
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.design.tokens.edge
import dev.terncode.design.tokens.well
import dev.terncode.feature.thread.ThreadHost
import dev.terncode.feature.thread.ThreadModel
import dev.terncode.feature.thread.model.AgentWork
import dev.terncode.feature.thread.model.CommandWork
import dev.terncode.feature.thread.model.LineOrder
import dev.terncode.feature.thread.model.StatusLine
import dev.terncode.feature.thread.model.WatchedPull
import dev.terncode.feature.thread.view.PullPhase
import dev.terncode.markdown.Target
import dev.terncode.markdown.TargetKind

private val RowPress = PressLook(radius = 12.dp)

/** The label of a line of background work opens its sheet, as T3's `onOpen`, and so does that of a worktree's setup; the other lines have no detail. */
internal fun lineOpener(model: ThreadModel, overlays: Overlays, host: ThreadHost, line: StatusLine): (() -> Unit)? {
    if (line.key == StatusLine.SETUP) return host::openSetup
    if (line.key == StatusLine.CAPTAIN) return host::openThreads
    if (line.key == StatusLine.AGENTS) return { overlays.openAgents(model, host) }
    if (line.order != LineOrder.StopBackground) return null
    return { overlays.openBackground(model, { a -> a.link?.let { host.openMention(Target(TargetKind.THREAD, it, a.title)) } }, host::openPull) }
}

/** What runs in the background, as the frame tells it now. A subagent opens its thread, a pull request its page. */
private fun Overlays.openBackground(model: ThreadModel, openAgent: (AgentWork) -> Unit, openPull: (String) -> Unit) {
    lateinit var close: () -> Unit
    val sheet = openSheet("Background work") {
        BackgroundSheet(theme, model, { a ->
            close()
            openAgent(a)
        }) { url ->
            close()
            openPull(url)
        }
    }
    close = sheet::close
}

@Composable
private fun BackgroundSheet(theme: Theme, model: ThreadModel, openAgent: (AgentWork) -> Unit, openPull: (String) -> Unit) {
    val frame by model.source.frame.collectAsState()
    val all = frame.bars.background
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).sheetBottom(8.dp)) {
        SheetHeader(theme, "Background work")
        if (all.isEmpty) {
            Text("Nothing running in the background.", Type.bodyM, theme.text.secondary, Modifier.fillMaxWidth().padding(24.dp))
            return@Column
        }
        if (all.agents.isNotEmpty()) SectionHeader(theme, "Subagents", place = HeaderPlace.Sheet)
        for (a in all.agents) key(a.id) { AgentRow(theme, a) { openAgent(a) } }
        for (w in all.work) key(w.id) { CommandRow(theme, model, w) }
        if (all.pulls.isNotEmpty()) Watches(theme, all.pulls, openPull)
    }
}

/** Its title, how it stands or what it asks, its time; under it what it said last. */
@Composable
private fun AgentRow(theme: Theme, a: AgentWork, onOpen: () -> Unit) {
    val openable = a.link != null
    Column(
        Modifier.fillMaxWidth()
            .then(if (openable) Modifier.tap(theme, RowPress, label = "Open subagent ${a.title}", onClick = onOpen) else Modifier.semantics(mergeDescendants = true) { })
            .heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(a.title, Type.labelL, theme.text.primary, Modifier.weight(1f), maxLines = 1)
            a.status?.let { Text(it, Type.labelS, if (a.asks) theme.accent.text else theme.text.tertiary, maxLines = 1) }
            if (a.since > 0L) Clock(theme, a.since)
            if (openable) Icon(Icons.ChevronRight, theme.text.tertiary, size = 12.dp)
        }
        a.progress?.let { Text(it, Type.labelS, theme.text.tertiary, maxLines = 1) }
    }
}

/** What it is for, or that it waits on the user; then the command in a box with what it prints now. */
@Composable
private fun CommandRow(theme: Theme, model: ThreadModel, w: CommandWork) {
    val headed = w.title != null || w.needsUser
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(6.dp)) {
        if (headed) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (w.needsUser) Icon(Icons.User, theme.text.primary, size = 15.dp)
            val name = w.title ?: "Command"
            Text(if (w.needsUser) "Waiting on you · $name" else name, Type.labelL, theme.text.primary, Modifier.weight(1f), maxLines = 2)
            if (w.since > 0L) Clock(theme, w.since)
        }
        if (w.command.isNotEmpty()) Command(theme, w.command, if (headed) 0L else w.since)
        w.liveItem?.let { LiveOutput(theme, model, it) }
    }
}

/** Four lines of it; a tap shows the rest. */
@Composable
private fun Command(theme: Theme, command: String, since: Long) {
    var whole by remember(command) { mutableStateOf(false) }
    var cut by remember(command) { mutableStateOf(false) }
    val ink = theme.text.primary
    Row(
        Modifier.fillMaxWidth().surface(theme.well, theme.edge, Radius.input)
            .then(if (cut || whole) Modifier.tap(theme, RowPress, label = if (whole) "Show less" else "Show more") { whole = !whole } else Modifier)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        Arrangement.spacedBy(8.dp),
    ) {
        Text("$", Type.codeS, theme.text.tertiary)
        BasicText(
            command.take(LONGEST), Modifier.weight(1f), Type.codeS, color = ColorProducer { ink }, overflow = TextOverflow.Ellipsis,
            maxLines = if (whole) Int.MAX_VALUE else SHORT, onTextLayout = { if (!whole) cut = it.hasVisualOverflow },
        )
        if (since > 0L) Clock(theme, since)
    }
}

private const val SHORT = 4
private const val LONGEST = 4_000

@Composable
private fun Watches(theme: Theme, pulls: List<WatchedPull>, open: (String) -> Unit) {
    var all by remember { mutableStateOf(true) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        SectionHeader(theme, "Watching ${pulls.size} pull ${if (pulls.size == 1) "request" else "requests"}", Modifier.weight(1f), place = HeaderPlace.Sheet)
        if (pulls.size > FEW) Row(Modifier.tap(theme, RowPress) { all = !all }.heightIn(min = 48.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (all) "Show less" else "Show ${pulls.size - FEW} more", Type.labelS, theme.text.secondary, maxLines = 1)
        }
    }
    val named = pulls.mapTo(HashSet()) { it.repository }.size > 1
    for (p in if (all) pulls else pulls.take(FEW)) key(p.id) { WatchRow(theme, p, named) { open(p.url) } }
}

private const val FEW = 3

/** `WatchRow`: its state, title, how big it is and what holds it up, and its checks. */
@Composable
private fun WatchRow(theme: Theme, p: WatchedPull, named: Boolean, onOpen: () -> Unit) {
    val checks = when (p.checks) {
        "passing" -> Triple(Icons.Check, theme.status.success, "checks passing")
        "failing" -> Triple(Icons.Warning, theme.status.dangerText, "checks failing")
        "pending" -> Triple(Icons.Clock, theme.status.warning, "checks pending")
        else -> null
    }
    val spoken = listOfNotNull(p.title, p.repository.ifEmpty { null }, p.phase?.name, p.note, checks?.third).joinToString(", ")
    Row(
        Modifier.fillMaxWidth()
            .then(if (p.url.isNotEmpty()) Modifier.tap(theme, RowPress, label = spoken, onClick = onOpen) else Modifier.semantics(mergeDescendants = true) { })
            .heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        Arrangement.spacedBy(12.dp),
        Alignment.CenterVertically,
    ) {
        Icon(pullIcon(p.phase), if (p.phase == PullPhase.Open) theme.status.success else theme.text.tertiary, size = 16.dp)
        Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
            Text(p.title, Type.labelL, theme.text.primary, maxLines = 2)
            if (p.added + p.removed > 0 || p.note != null || named) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (p.added + p.removed > 0) LineCounts(theme, p.added, p.removed)
                if (named && p.repository.isNotEmpty()) Text(p.repository, Type.labelS, theme.text.tertiary, Modifier.weight(1f, fill = false), maxLines = 1)
                p.note?.let { Text(it, Type.labelS, if (p.conflict) theme.status.dangerText else theme.text.tertiary, Modifier.weight(1f, fill = false), maxLines = 1) }
            }
        }
        checks?.let { (icon, ink, _) -> Icon(icon, ink, size = 15.dp) }
    }
}
