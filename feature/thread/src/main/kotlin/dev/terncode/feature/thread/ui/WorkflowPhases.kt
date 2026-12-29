// Follows T3 Code apps/mobile/src/features/threads/thread-workflow-opening.tsx at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.thread.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Text
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.feature.thread.ThreadModel
import dev.terncode.feature.thread.model.AgentCard

/** The workflow's agents by phase, as they stand now; a tap opens an agent's thread. Nothing until the thread that started it is read. */
@Composable
internal fun WorkflowPhases(theme: Theme, model: ThreadModel, actions: ItemActions) {
    val frame = model.source.frame.collectAsState()
    val group = remember(model) { derivedStateOf { frame.value.workflow } }.value ?: return
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        group.agents()?.let { Text(it, Type.labelM, theme.text.secondary, Modifier.padding(horizontal = 16.dp)) }
        for (p in group.phases) key(p.key) {
            Text("${p.title} · ${p.settled}/${p.members.size}", Type.labelL, theme.text.primary, Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 2.dp).semantics { heading() })
            for (m in p.members) key(m.index) {
                MemberRow(theme, m, start = 16.dp) { m.childThreadId?.let { actions.openAgent(AgentCard(m.title, statusOf(m.status), toneOf(m.status), link = "t3-thread://v1/$it")) } }
            }
        }
    }
}
