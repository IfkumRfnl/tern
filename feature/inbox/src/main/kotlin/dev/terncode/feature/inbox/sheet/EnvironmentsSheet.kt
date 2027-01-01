package dev.terncode.feature.inbox.sheet

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.Text
import dev.terncode.design.components.Toggle
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.IconShape
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.SheetHeader
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.feature.inbox.list.InboxListState
import dev.terncode.feature.inbox.model.InboxAction
import dev.terncode.feature.inbox.model.InboxEnvironment
import dev.terncode.feature.inbox.model.InboxSource
import dev.terncode.feature.inbox.model.LinkStatus
import dev.terncode.feature.inbox.model.MachineKind
import dev.terncode.feature.inbox.row.tint

private fun MachineKind.icon(): IconShape = when (this) {
    MachineKind.Desktop -> Icons.Monitor
    MachineKind.Laptop -> Icons.Laptop
    MachineKind.Cloud -> Icons.Cloud
    MachineKind.Server -> Icons.Server
    MachineKind.Linux -> Icons.Terminal
}

/** Status, route and latency of each machine, its switch whatever its connection does, as T3 has it, reconnect, add. */
@Composable
internal fun EnvironmentsSheet(theme: Theme, list: InboxListState, source: InboxSource, onAdd: () -> Unit) {
    Column(Modifier.verticalScroll(rememberScrollState())) {
        SheetHeader(theme, "Environments")
        for (e in list.state.environments) EnvironmentRow(theme, e, source)
        Row(
            Modifier
                .tap(theme, onClick = onAdd)
                .fillMaxWidth()
                .defaultMinSize(minHeight = 56.dp)
                .padding(horizontal = 16.dp, vertical = 6.dp),
            Arrangement.spacedBy(12.dp),
            Alignment.CenterVertically,
        ) {
            Box(Modifier.size(36.dp, 20.dp), Alignment.Center) { Icon(Icons.Plus, theme.text.secondary) }
            Text("Add an environment", Type.bodyM, theme.text.primary)
        }
        Spacer(Modifier.height(12.dp))
        Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
    }
}

@Composable
private fun EnvironmentRow(theme: Theme, e: InboxEnvironment, source: InboxSource) {
    Row(
        Modifier.fillMaxWidth().defaultMinSize(minHeight = 64.dp).padding(start = 16.dp, top = 8.dp, end = 12.dp, bottom = 8.dp),
        Arrangement.spacedBy(12.dp),
        Alignment.CenterVertically,
    ) {
        Box(Modifier.size(36.dp).surface(Color.Transparent, theme.stroke.strong, Radius.avatar), Alignment.Center) {
            Icon(e.kind.icon(), theme.tint(e.tint))
        }
        Column(Modifier.weight(1f)) {
            Text(e.name, Type.bodyM, theme.text.primary, maxLines = 1)
            Text(statusLine(e), Type.labelM, if (e.link.online) theme.text.secondary else theme.text.tertiary, maxLines = 1)
        }
        // While it connects it tries again by itself; one that has stopped waits for the user.
        if (e.isOn && e.link.status == LinkStatus.Offline) IconButton(theme, Icons.Refresh, "Reconnect ${e.name}") { source.dispatch(InboxAction.Reconnect(e.id)) }
        Toggle(theme, e.isOn && e.shown, e.name, under = theme.bg.overlay) { source.dispatch(InboxAction.SwitchEnvironment(e.id, it)) }
    }
}

internal fun statusLine(e: InboxEnvironment): String = if (!e.isOn) "Off" else if (!e.shown) "Hidden from the list" else when (e.link.status) {
    LinkStatus.Online -> if (e.link.pingMs > 0) "${e.link.route} · ${e.link.pingMs} ms" else e.link.route
    LinkStatus.Connecting -> e.link.problem.ifEmpty { "Connecting" }
    LinkStatus.Offline -> if (e.link.problem.isNotEmpty()) e.link.problem else if (e.link.seen.isEmpty()) "Offline" else "Offline, seen ${e.link.seen}"
}
