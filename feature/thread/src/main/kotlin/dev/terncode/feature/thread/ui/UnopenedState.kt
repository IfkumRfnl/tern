// The states and their buttons follow T3 Code apps/mobile/src/features/threads/ThreadRouteScreen.tsx
// (ThreadUnavailableScreen, ThreadConnectionWaitScreen) at 678a906e (MIT, see NOTICE).
package dev.terncode.feature.thread.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.Text
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.feature.thread.ThreadHost
import dev.terncode.feature.thread.ThreadModel
import dev.terncode.feature.thread.view.ThreadAction
import dev.terncode.feature.thread.view.Unopened
import dev.terncode.feature.thread.view.UnopenedKind

/** Why the thread cannot open yet, in the place of its rows, with what can be done about it. */
@Composable
internal fun UnopenedState(theme: Theme, u: Unopened, model: ThreadModel, host: ThreadHost, modifier: Modifier) {
    val m = u.machine.ifEmpty { "The machine" }
    val (title, detail) = when (u.kind) {
        UnopenedKind.NoMachine -> "Machine not added" to "Add it to open this thread."
        UnopenedKind.Unsupported -> "Client not supported" to "Use compatible versions of the app and server to connect."
        UnopenedKind.SwitchedOff -> "$m is switched off" to "Turn it on to open this thread."
        UnopenedKind.Connecting -> "Connecting to $m" to "The thread opens once it connects."
        UnopenedKind.Unreachable -> "Can't reach $m" to "The thread opens once it connects."
    }
    Column(
        modifier.fillMaxSize().padding(horizontal = 32.dp).semantics { liveRegion = LiveRegionMode.Polite },
        Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
        Alignment.CenterHorizontally,
    ) {
        Text(title, Type.titleM.copy(textAlign = TextAlign.Center), theme.text.primary)
        Text(detail, Type.bodyM.copy(textAlign = TextAlign.Center), theme.text.secondary)
        Row(Modifier.padding(top = 8.dp), Arrangement.spacedBy(8.dp)) {
            when (u.kind) {
                UnopenedKind.NoMachine -> Button(theme, "Add machine", kind = ButtonKind.Primary, small = true, onClick = host::addMachine)
                UnopenedKind.Unsupported -> Button(theme, "Connections", kind = ButtonKind.Primary, small = true, onClick = host::openConnections)
                else -> {
                    val connecting = u.kind == UnopenedKind.Connecting
                    val label = when (u.kind) { UnopenedKind.SwitchedOff -> "Turn on"; UnopenedKind.Connecting -> "Retrying…"; else -> "Retry" }
                    Button(theme, label, kind = ButtonKind.Primary, small = true, enabled = !connecting) {
                        model.send(if (u.kind == UnopenedKind.SwitchedOff) ThreadAction.TurnOn else ThreadAction.Reconnect)
                    }
                    Button(theme, "Connections", small = true, onClick = host::openConnections)
                }
            }
        }
    }
}
