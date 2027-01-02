// The look follows T3 Code apps/mobile/src/features/threads/thread-context-divider.tsx (`ThreadStatusLine`) at 2fe9f932
// (MIT, see NOTICE). As in T3, they close the feed.
package dev.terncode.feature.thread.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Text
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.feature.thread.model.LineMark
import dev.terncode.feature.thread.model.LineOrder
import dev.terncode.feature.thread.model.StatusLine
import kotlinx.coroutines.delay

private val LinePress = PressLook(radius = 8.dp)

/**
 * "Running 2 commands · Stop", "Snoozed, 2h left · Wake now", "Settled · Un-settle", "Woke from snooze · Dismiss". [open]:
 * the label opens the state's detail (the background work).
 */
@Composable
internal fun StatusLineRow(theme: Theme, line: StatusLine, readOnly: Boolean, open: (() -> Unit)?, act: () -> Unit) {
    // Its action's words while it is on its way; a new line from the machine ends that, and so does T3's retry time.
    var doing by remember(line) { mutableStateOf(false) }
    LaunchedEffect(doing) {
        if (doing) {
            delay(RETRY_MS)
            doing = false
        }
    }
    val enabled = line.allowed && !readOnly && !doing
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f, fill = false)
                .then(if (open != null) Modifier.tap(theme, LinePress, label = line.spoken, onClick = open) else Modifier.semantics(mergeDescendants = true) { contentDescription = line.spoken })
                .defaultMinSize(minHeight = if (open != null) 40.dp else 0.dp).padding(vertical = 4.dp),
            Arrangement.spacedBy(6.dp),
            Alignment.CenterVertically,
        ) {
            val asks = line.mark == LineMark.CaptainAsks
            Icon(iconOf(line.mark), if (asks) theme.status.warning else theme.text.tertiary, size = 13.dp)
            Text(line.label, Type.labelS, if (asks) theme.status.warning else theme.text.secondary, maxLines = 1)
        }
        if (line.action.isEmpty()) return@Row
        Text("·", Type.labelS, theme.text.tertiary)
        Box(
            Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 40.dp)
                .tap(theme, LinePress, enabled = enabled, label = if (line.order == LineOrder.StopBackground) "Stop background work" else line.action) {
                    doing = true
                    act()
                }
                .padding(horizontal = 4.dp),
            Alignment.CenterStart,
        ) {
            Text(if (doing) line.doing else line.action, Type.labelS, if (enabled) theme.text.primary else theme.text.tertiary, maxLines = 1)
        }
    }
}

/** `BACKGROUND_WORK_STOP_RETRY_AFTER_MS`: the Claude adapter forces a stuck query closed after 10 seconds. */
private const val RETRY_MS = 10_000L

private fun iconOf(mark: LineMark) = when (mark) {
    LineMark.Terminal -> Icons.Terminal
    LineMark.People -> Icons.Agents
    LineMark.User -> Icons.User
    LineMark.Alarm -> Icons.Clock
    LineMark.Settled -> Icons.Check
    LineMark.Merged -> Icons.Merged
    LineMark.Captain -> Icons.Circling
    LineMark.CaptainAsks -> Icons.Question
    LineMark.CaptainSilent -> Icons.Alert
}
