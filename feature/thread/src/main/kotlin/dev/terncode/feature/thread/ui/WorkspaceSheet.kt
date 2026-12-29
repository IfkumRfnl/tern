package dev.terncode.feature.thread.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.ListRow
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.sheetBottom
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Space
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.design.tokens.tabular
import dev.terncode.feature.thread.view.LinkedPull
import dev.terncode.feature.thread.view.PullMark
import dev.terncode.feature.thread.view.PullPhase
import dev.terncode.feature.thread.view.ThreadFrame
import dev.terncode.feature.thread.view.Workspace
import dev.terncode.feature.thread.view.WorkspaceTool
import dev.terncode.feature.thread.view.changesWords

private val Counts = Type.ui(12f, 16f, 500).tabular()
private val Branch = Type.code(13f, 18f)
private val Mono = Type.code(13f, 18f)
private val CardTitle = Type.ui(15f, 22f, 500)

/** `.wsheet`: one row per tool, with what it is doing. The thread's pull requests come first, as in T3's branch menu. */
@Composable
internal fun WorkspaceSheet(theme: Theme, frame: ThreadFrame, open: (WorkspaceTool) -> Unit, openPull: (String) -> Unit) {
    val w = frame.workspace
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).sheetBottom(8.dp)) {
        Column(Modifier.fillMaxWidth().defaultMinSize(minHeight = 52.dp).padding(horizontal = 16.dp), Arrangement.Center) {
            Text(frame.project, Type.titleM, theme.text.primary, Modifier.semantics { heading() }, maxLines = 1)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Branch, theme.text.secondary, size = 14.dp)
                Text(w.branch.ifEmpty { "Current checkout" }, Branch, theme.text.secondary, maxLines = 1)
            }
        }
        Linked(theme, w.linked, openPull) { open(WorkspaceTool.PullRequest) }
        Changes(theme, w) { open(WorkspaceTool.Changes) }
        Tools(theme, w, open)
    }
}

/** The first few of the thread's pull requests, then a row that leads to all of them (T3 4d7a7c2ad). */
@Composable
private fun Linked(theme: Theme, linked: List<LinkedPull>, openPull: (String) -> Unit, openAll: () -> Unit) {
    linked.take(INLINE_PULLS).forEach { p ->
        ListRow(theme, p.title, icon = pullIcon(p.phase), sub = p.subtitle, onClick = { openPull(p.url) })
    }
    if (linked.size > INLINE_PULLS) {
        ListRow(theme, "Linked pull requests", icon = Icons.Stack, sub = "${linked.count { it.open }} open · ${linked.size} linked", onClick = openAll)
    }
}

private const val INLINE_PULLS = 3

internal fun pullIcon(phase: PullPhase?) = when (phase) {
    PullPhase.Merged -> Icons.Merged
    PullPhase.Closed -> Icons.Close
    PullPhase.Draft -> Icons.Pencil
    else -> Icons.PullRequest
}

private val CardPress = PressLook(radius = Radius.input)

/** `.wcard` */
@Composable
private fun Changes(theme: Theme, w: Workspace, onClick: () -> Unit) {
    Column(
        Modifier.padding(horizontal = Space.gutter, vertical = 8.dp).fillMaxWidth()
            .tap(theme, CardPress, onClick = onClick)
            .surface(Color.Transparent, theme.stroke.strong, Radius.input)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        Arrangement.spacedBy(2.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Changes", CardTitle, theme.text.primary, Modifier.weight(1f), maxLines = 1)
            if (w.hasChanges) LineCounts(theme, w.added, w.removed)
        }
        Text(w.changesWords(), Type.labelM, theme.text.secondary, maxLines = 1)
        if (w.hasChanges) Meter(theme, w)
    }
}

@Composable
internal fun LineCounts(theme: Theme, added: Int, removed: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        if (added > 0 || removed == 0) Text("+$added", Counts, theme.status.success, maxLines = 1)
        if (removed > 0) Text("−$removed", Counts, theme.status.dangerText, maxLines = 1)
    }
}

/** `.dbar` */
@Composable
private fun Meter(theme: Theme, w: Workspace) {
    Spacer(
        Modifier.padding(top = 8.dp).fillMaxWidth().height(4.dp).drawBehind {
            val gap = 2.dp.toPx()
            val r = CornerRadius(2.dp.toPx())
            val removed = maxOf(w.removed, 1)
            val first = (size.width - gap) * w.added / (w.added + removed)
            drawRoundRect(theme.status.success, Offset.Zero, Size(first, size.height), r)
            drawRoundRect(theme.status.danger, Offset(first + gap, 0f), Size(size.width - gap - first, size.height), r)
        },
    )
}

@Composable
private fun Tools(theme: Theme, w: Workspace, open: (WorkspaceTool) -> Unit) {
    val t = w.tools
    ListRow(theme, "Files", icon = Icons.Folder, onClick = { open(WorkspaceTool.Files) })
    ListRow(theme, "Terminal", icon = Icons.Terminal, onClick = { open(WorkspaceTool.Terminal) }) {
        if (t.terminal.isNotEmpty()) {
            val live = theme.status.success
            Spacer(Modifier.size(7.dp).drawBehind { drawCircle(live) })
            Text(t.terminal, Mono, theme.text.tertiary, maxLines = 1)
        }
    }
    Value(theme, "Browser", Icons.Globe, t.browser) { open(WorkspaceTool.Browser) }
    Value(theme, "Devices", Icons.Phone, "") { open(WorkspaceTool.Devices) }
    Value(theme, "Git", Icons.Branch, t.git) { open(WorkspaceTool.Git) }
    ListRow(theme, "Pull request", icon = Icons.PullRequest, onClick = { open(WorkspaceTool.PullRequest) }) { Pull(theme, t.pull) }
    Value(theme, "Agents", Icons.Agents, countOf(t.agents)) { open(WorkspaceTool.Agents) }
    Value(theme, "Background work", Icons.Layers, countOf(t.background)) { open(WorkspaceTool.Background) }
    if (t.sideChats > 0) Value(theme, "Side chats", Icons.Question, countOf(t.sideChats)) { open(WorkspaceTool.SideChats) }
}

private fun countOf(n: Int) = if (n > 0) n.toString() else ""

@Composable
private fun Value(theme: Theme, title: String, icon: dev.terncode.design.icons.IconShape, value: String, onClick: () -> Unit) {
    ListRow(theme, title, icon = icon, onClick = onClick) {
        if (value.isNotEmpty()) Text(value, Type.labelM, theme.text.tertiary, maxLines = 1)
    }
}

@Composable
private fun Pull(theme: Theme, pull: PullMark?) {
    if (pull == null) return Text("None", Type.labelM, theme.text.tertiary, maxLines = 1)
    val ink = when (pull.phase) {
        PullPhase.Open -> theme.status.success
        PullPhase.Merged -> theme.status.merged
        PullPhase.Closed, PullPhase.Draft -> theme.text.secondary
    }
    Text("#${pull.number} ${pull.phase.name.lowercase()}", Type.ui(12f, 16f, 500), ink, maxLines = 1)
}
