// What the page lists and offers follows T3 Code apps/mobile-nitro's Home Screen widgets settings at bd8b92385 (MIT, see NOTICE).
package dev.terncode.shell

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.terncode.calls.trouble
import dev.terncode.design.components.CardGroup
import dev.terncode.design.components.HeaderPlace
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.ListRow
import dev.terncode.design.components.SectionHeader
import dev.terncode.design.components.divider
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.Choice
import dev.terncode.design.page.Page
import dev.terncode.design.page.PageWords
import dev.terncode.design.page.choose
import dev.terncode.design.page.confirm
import dev.terncode.design.tokens.Theme
import dev.terncode.live.Backend
import dev.terncode.nav.Destination
import dev.terncode.widgets.HomeWidget
import dev.terncode.widgets.HomeWidgets
import dev.terncode.widgets.WidgetsState
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A machine knows of such widgets, or did when the app last heard of it. */
@Composable
internal fun hasHomeWidgets(): Boolean {
    val desk = HomeWidgets.running.collectAsState().value ?: return false
    val states by desk.states.collectAsState()
    val widgets by desk.widgets.collectAsState()
    return widgets.isNotEmpty() || states.values.any { it == WidgetsState.Here }
}

/** The widgets that the agents of all machines made. */
@Composable
internal fun HomeWidgetsPage(theme: Theme, backend: Backend, overlays: Overlays, open: (Destination) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val desk = HomeWidgets.running.collectAsState().value
    val states = desk?.states?.collectAsState()?.value.orEmpty()
    val widgets = desk?.widgets?.collectAsState()?.value.orEmpty()
    val inbox by backend.inbox.state.collectAsState()

    fun thread(w: HomeWidget) = w.threadId?.let { open(Destination.Thread(w.environmentId, it)) }

    fun more(w: HomeWidget) = overlays.choose(
        w.title,
        listOfNotNull(
            Choice(WidgetChoice.Add, "Add to home screen", icon = Icons.Plus),
            if (w.threadId != null) Choice(WidgetChoice.Open, "Open thread", icon = Icons.Thought) else null,
            if (backend.calls(w.environmentId).grants.value.may("homeWidgets.delete")) Choice(WidgetChoice.Delete, "Delete", icon = Icons.Trash, danger = true) else null,
        ),
    ) { act ->
        when (act) {
            WidgetChoice.Add -> addToHome(context, w, overlays)
            WidgetChoice.Open -> thread(w)
            WidgetChoice.Delete -> overlays.confirm("Delete “${w.title}”?", "It goes from ${w.machine.ifEmpty { "its machine" }} and from every phone that shows it.", "Delete") {
                overlays.launch {
                    val calls = backend.calls(w.environmentId)
                    overlays.toast(calls.ask("homeWidgets.delete", buildJsonObject { put("id", w.id) }).trouble(calls.name) ?: "Deleted")
                }
            }
        }
    }

    Page(theme, "Home screen widgets", onBack) {
        item("about") { PageWords(theme, "Ask an agent for a widget, such as a build status or a checklist, and add it to your home screen from here. It is brought up to date while the app is open.") }
        for (machine in inbox.environments) {
            val state = states[machine.id]
            val all = widgets.filter { it.environmentId == machine.id }
            // An older machine has nothing to say here.
            if (state == WidgetsState.Unknown && all.isEmpty()) continue
            item("head ${machine.id}") { SectionHeader(theme, machine.name, place = HeaderPlace.Group) }
            if (state is WidgetsState.Failed) item("bad ${machine.id}") { PageWords(theme, state.words, bad = true) }
            if (all.isEmpty()) {
                if (state !is WidgetsState.Failed) item("none ${machine.id}") {
                    PageWords(theme, if (state == WidgetsState.Here) "No widgets yet." else if (machine.link.online) "Loading widgets…" else "Not connected.")
                }
                continue
            }
            item("all ${machine.id}") {
                CardGroup(theme) {
                    Column {
                        all.forEachIndexed { i, w ->
                            ListRow(theme, w.title, if (i > 0) Modifier.divider(theme, 16.dp) else Modifier, sub = w.summary.ifEmpty { null }, onClick = { if (thread(w) == null) more(w) }) {
                                IconButton(theme, Icons.More, "More for ${w.title}") { more(w) }
                            }
                        }
                    }
                }
            }
        }
    }
}

private enum class WidgetChoice { Add, Open, Delete }
