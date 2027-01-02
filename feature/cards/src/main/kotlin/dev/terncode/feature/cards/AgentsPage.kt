package dev.terncode.feature.cards

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.HeaderPlace
import dev.terncode.design.components.SectionHeader
import dev.terncode.design.components.Text
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.Page
import dev.terncode.design.page.PageWords
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

enum class AgentTone { Working, Waiting, Done, Failed, Stopped }

/** [threadId]: where it can be read. [place]: the machine, when it is another one. */
@Immutable
data class AgentRow(val id: String, val title: String, val detail: String, val status: String, val tone: AgentTone, val threadId: String?, val place: String, val canStop: Boolean, val environmentId: String = "")

@Immutable
data class WorkRow(val id: String, val title: String, val kind: String, val threadId: String?)

/** [turn]: the agents of the turn that had some last. */
@Immutable
data class AgentsState(val agents: List<AgentRow> = emptyList(), val work: List<WorkRow> = emptyList())

interface AgentsSource {
    val agents: StateFlow<AgentsState>

    /** Null when the machine took it, else what the user is told. */
    suspend fun stop(id: String): String?
}

/** The agents of a thread, and what it has running beside its turn. */
@Composable
fun AgentsPage(theme: Theme, source: AgentsSource, overlays: Overlays, onOpen: (environmentId: String, threadId: String, place: String, title: String) -> Unit, onBack: () -> Unit) {
    val state by source.agents.collectAsState()
    val scope = rememberCoroutineScope()
    Page(theme, "Agents and background work", onBack) {
        if (state.agents.isEmpty() && state.work.isEmpty()) item("none") { PageWords(theme, "No agents in this thread, and nothing runs in the background.") }
        val (going, over) = state.agents.partition { it.tone == AgentTone.Working || it.tone == AgentTone.Waiting }
        agents(theme, "Working", going, onOpen) { row -> scope.launch { source.stop(row.id)?.let(overlays::toast) } }
        if (state.work.isNotEmpty()) {
            item("work") { SectionHeader(theme, "In the background", count = state.work.size.toString(), place = HeaderPlace.List) }
            items(state.work, { "w" + it.id }) { w ->
                Line(theme, theme.accent.base, w.title, w.kind, "", w.threadId?.let { id -> { onOpen("", id, "", w.title) } })
            }
        }
        agents(theme, "Done", over, onOpen) { }
    }
}

private fun LazyListScope.agents(theme: Theme, title: String, rows: List<AgentRow>, onOpen: (String, String, String, String) -> Unit, onStop: (AgentRow) -> Unit) {
    if (rows.isEmpty()) return
    item(title) { SectionHeader(theme, title, count = rows.size.toString(), place = HeaderPlace.List) }
    items(rows, { it.id }) { a ->
        val about = listOf(a.status, a.place).filter { it.isNotEmpty() }.joinToString(" · ")
        Line(theme, dot(theme, a.tone), a.title, about, a.detail, a.threadId?.let { id -> { onOpen(a.environmentId, id, a.place, a.title) } }) {
            if (a.canStop) Button(theme, "Stop", kind = ButtonKind.Quiet, small = true) { onStop(a) }
        }
    }
}

internal fun dot(theme: Theme, tone: AgentTone): Color = when (tone) {
    AgentTone.Working -> theme.accent.base
    AgentTone.Waiting -> theme.status.warning
    AgentTone.Done -> theme.status.success
    AgentTone.Failed -> theme.status.danger
    AgentTone.Stopped -> theme.text.tertiary
}

@Composable
internal fun Line(theme: Theme, dot: Color, title: String, about: String, detail: String, onOpen: (() -> Unit)?, end: @Composable () -> Unit = {}) {
    Row(
        (if (onOpen == null) Modifier else Modifier.tap(theme, onClick = onOpen)).fillMaxWidth().defaultMinSize(minHeight = 60.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        Spacer(Modifier.size(8.dp).drawBehind { drawCircle(dot) })
        Column(Modifier.weight(1f)) {
            Text(title, Type.bodyM, theme.text.primary, maxLines = 1)
            if (detail.isNotEmpty()) Text(detail, Type.labelM, theme.text.secondary, maxLines = 2)
            Text(about, Type.labelM, theme.text.tertiary, maxLines = 1)
        }
        end()
        if (onOpen != null) Icon(Icons.ChevronRight, theme.text.tertiary, size = 16.dp)
    }
}
