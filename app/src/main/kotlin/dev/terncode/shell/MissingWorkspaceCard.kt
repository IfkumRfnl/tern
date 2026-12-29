// The card follows T3 Code apps/mobile/src/features/threads/ThreadWorkspaceSheet.tsx (MissingWorkspaceCard,
// ThreadWorkspaceSheet in scratch mode) at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.shell

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.trouble
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.ask
import dev.terncode.design.page.confirm
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.live.Missing
import dev.terncode.live.MissingWorkspace
import dev.terncode.nav.Destination
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * T3's "Workspace folder missing" card, above the run strip: the folder the thread worked in is gone. Choose another folder,
 * continue without a project, or check again. Gone by itself once the folder is back or the thread moved.
 */
@Composable
internal fun MissingWorkspaceSlot(theme: Theme, app: AppModel, to: Destination.Thread) {
    val backend = app.phone?.backend ?: return
    val key = remember(to) { ThreadKey(to.environmentId, to.threadId) }
    val calls = remember(to) { backend.calls(to.environmentId) }
    val missing by remember(to) {
        backend.inbox.state.map { _ ->
            backend.inbox.shell(key)?.let { MissingWorkspace.of(it, backend.projectPath(key.environmentId, it.projectId), calls) }
        }.distinctUntilChanged()
    }.collectAsState(null)
    val now = missing ?: return
    var again by remember { mutableIntStateOf(0) }
    var there by remember(now.path, now.failure) { mutableStateOf<Boolean?>(false) }
    var checking by remember { mutableStateOf(true) }
    LaunchedEffect(now.path, now.failure, again) {
        checking = true
        there = MissingWorkspace.isThere(calls, now.path)
        checking = false
    }
    // The folder is back, or the check failed: nothing stands in the way.
    if (there != false) return
    val overlays = app.overlays ?: return
    Card(theme, now, checking, { again++ }) { what -> act(app, overlays, calls, to.threadId, now, what) }
}

private enum class Act { Folder, Scratch }

@Composable
private fun Card(theme: Theme, m: Missing, checking: Boolean, check: () -> Unit, act: (Act) -> Unit) {
    Column(
        Modifier.padding(vertical = 8.dp).fillMaxWidth().surface(theme.status.subtle.warning, theme.status.warning, Radius.card).padding(14.dp),
        Arrangement.spacedBy(8.dp),
    ) {
        Text("Workspace folder missing", Type.titleM, theme.text.primary, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        Text(m.path, Type.codeS, theme.text.secondary)
        if (m.canMove) {
            Button(theme, if (m.changeProject) "Change project folder" else "Choose folder", Modifier.fillMaxWidth(), small = true) { act(Act.Folder) }
            Button(theme, "Continue without project", Modifier.fillMaxWidth(), small = true) { act(Act.Scratch) }
        }
        Button(theme, if (checking) "Checking…" else "Check again", Modifier.fillMaxWidth(), ButtonKind.Quiet, enabled = !checking, small = true) { check() }
    }
}

private fun act(app: AppModel, overlays: Overlays, calls: MachineCalls, threadId: String, m: Missing, what: Act) {
    fun move(body: kotlinx.serialization.json.JsonObject, done: String) = app.scope.launch {
        overlays.toast(calls.ask("threads.moveWorkspace", body).trouble(calls.name) ?: done)
    }
    when (what) {
        // T3 picks the folder on a page of the machine's folders; here its path is typed, as the machine names it.
        Act.Folder -> overlays.ask(
            if (m.changeProject) "Change project folder" else "Choose a workspace folder", "Folder", "Use folder",
            start = m.path, about = "A folder on ${calls.name}. The conversation stays with the thread.", exact = true,
        ) { path -> move(MissingWorkspace.toFolder(threadId, path, m.changeProject), "It works in $path now") }
        Act.Scratch -> overlays.confirm("Continue without project", "This thread will continue in an empty folder. Its conversation stays here.", "Continue", danger = false) {
            move(moveWorkspace(threadId, null), "It goes on without a project")
        }
    }
}
