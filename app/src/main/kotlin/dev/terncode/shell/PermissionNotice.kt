// Follows T3 Code apps/mobile/src/features/connection/permissionUpdateNotice.ts at bd8b92385 (MIT, see NOTICE).
package dev.terncode.shell

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.terncode.calls.MachineCalls
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.Text
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.overlay.SheetHeader
import dev.terncode.design.overlay.sheetBottom
import dev.terncode.design.tokens.Type
import dev.terncode.live.Backend
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map

/** Says once for each machine that this phone is paired with it from before its permissions were split up. One after the other. */
@Composable
internal fun PermissionNotice(backend: Backend, overlays: Overlays, pair: () -> Unit) {
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(backend, overlays, owner) {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val machines = backend.inbox.state.map { s -> s.environments.map { it.id } }.distinctUntilChanged().map { ids -> ids.map(backend::calls) }
            while (true) {
                val old = legacy(machines) { it in backend.prefs.permissionsTold }.first()
                tell(overlays, old.name, pair)
                backend.prefs.permissionsTold(old.environmentId)
            }
        }
    }
}

/** The first machine with an old pairing that the user was not told of. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun legacy(machines: Flow<List<MachineCalls>>, isTold: (String) -> Boolean): Flow<MachineCalls> = machines.flatMapLatest { all ->
    if (all.isEmpty()) emptyFlow() else combine(all.map { m -> m.grants.map { it.isLegacy } }) { are -> all.filterIndexed { i, m -> are[i] && !isTold(m.environmentId) }.firstOrNull() }
}.filterNotNull()

/** Returns when it was put away. */
private suspend fun tell(overlays: Overlays, name: String, pair: () -> Unit) {
    val closed = CompletableDeferred<Unit>()
    val title = "Permissions have changed for $name"
    val sheet = overlays.openSheet(title, onClosed = { closed.complete(Unit) }) { sheet ->
        val theme = overlays.theme
        Column(Modifier.fillMaxWidth().sheetBottom(16.dp)) {
            SheetHeader(theme, title)
            Column(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(16.dp)) {
                Text("This connection still uses the old permissions, so some actions may no longer be available. Pair again using a new link with the permissions you need.", Type.bodyM, theme.text.secondary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(theme, "Pair again", Modifier.weight(1f)) {
                        sheet.close()
                        pair()
                    }
                    Button(theme, "Got it", Modifier.weight(1f), ButtonKind.Primary) { sheet.close() }
                }
            }
        }
    }
    try {
        closed.await()
    } finally {
        // The app was left over it: it comes again with the app, and not twice.
        if (!closed.isCompleted) sheet.close()
    }
}
