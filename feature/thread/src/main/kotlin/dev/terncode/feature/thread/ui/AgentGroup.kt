// The helpers of one turn as one row follow T3 Code apps/mobile/src/features/threads/thread-subagent-group.tsx and
// packages/client-runtime/src/state/subagentDisplay.ts (summarizeSubagentStatuses) at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.thread.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Text
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Space
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.feature.thread.model.AgentBlock
import dev.terncode.feature.thread.model.AgentCard
import dev.terncode.feature.thread.model.AgentTone

private val MorePress = PressLook(radius = Radius.input)

/**
 * The agents of a turn that stand together, as T3 mobile's `mobileAgentRows`: those that failed or wait, and two of the
 * others, at work first, in the order they were started; the rest behind "+3".
 */
@Composable
internal fun AgentGroup(theme: Theme, b: AgentBlock, actions: ItemActions) {
    val all = listOf(b.agent) + b.others
    var open by rememberSaveable(b.key.toString()) { mutableStateOf(false) }
    val routine = all.indices.filter { !all[it].urgent }.sortedBy { if (all[it].tone == AgentTone.Working) 0 else 1 }
    val hidden = if (open) emptySet() else routine.drop(SHOWN).toSet()
    Column(Modifier.padding(start = Space.gutter, top = b.top.dp, end = Space.gutter).fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
        for ((i, c) in all.withIndex()) if (i !in hidden) key(i) { AgentCardView(theme, c, actions) }
        if (routine.size > SHOWN) {
            val more = routine.size - SHOWN
            Row(
                Modifier.tap(theme, MorePress, label = if (open) "Show fewer agents" else "Show $more more agents") { open = !open }
                    .semantics(mergeDescendants = true) { stateDescription = if (open) "Expanded" else "Collapsed" }
                    .defaultMinSize(minHeight = 40.dp).padding(horizontal = 14.dp),
                Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
            ) {
                Text(if (open) "Show less" else "+$more", Type.labelL, theme.text.secondary, maxLines = 1)
                Text(summaryOf(all), Type.labelS, theme.text.tertiary, maxLines = 1)
                Icon(if (open) Icons.ChevronDown else Icons.ChevronRight, theme.text.tertiary, size = 12.dp)
            }
        }
    }
}

/** T3's summarizeSubagentStatuses. */
internal fun summaryOf(all: List<AgentCard>): String {
    val counts = linkedMapOf("working" to 0, "done" to 0, "failed" to 0, "stopped" to 0, "idle" to 0)
    for (c in all) {
        val k = when (c.status) {
            "Working", "Waiting" -> "working"
            "Completed" -> "done"
            "Failed" -> "failed"
            "Idle" -> "idle"
            else -> "stopped"
        }
        counts[k] = counts.getValue(k) + 1
    }
    return counts.filter { it.value > 0 }.map { "${it.value} ${it.key}" }.joinToString(" · ")
}

private const val SHOWN = 2
