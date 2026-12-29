// A workflow in the agents sheet follows T3 Code apps/mobile/src/features/threads/ThreadWorkflowGroup.tsx and
// SubagentStopButton.tsx at 678a906e (MIT, see NOTICE).
package dev.terncode.feature.thread.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Chip
import dev.terncode.design.components.ChipTone
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.Text
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.feature.thread.model.AgentCard
import dev.terncode.feature.thread.model.AgentTone
import dev.terncode.feature.thread.model.RailTone
import dev.terncode.feature.thread.model.WorkflowGroup
import dev.terncode.feature.thread.model.WorkflowMember
import dev.terncode.protocol.model.ItemStatus

private val Press = PressLook(radius = 12.dp)

/** "{label} workflow, {status}": a tap opens its current phase; the rail picks another; a member opens its thread. */
@Composable
internal fun WorkflowRow(theme: Theme, c: AgentCard, group: WorkflowGroup, open: (AgentCard) -> Unit, stop: () -> Unit) {
    var selected by rememberSaveable(c.id) { mutableStateOf<String?>(null) }
    val phase = group.phases.firstOrNull { it.key == selected }
    val line = theme.stroke.subtle
    Column(Modifier.fillMaxWidth().drawBehind { drawLine(line, Offset(0f, size.height), Offset(size.width, size.height), 1f) }) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).tap(theme, Press, label = "${group.label} workflow, ${c.status}") { selected = group.next(selected) }.padding(vertical = 14.dp),
                Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
            ) {
                Box(Modifier.height(20.dp), Alignment.Center) { Dot(dotOf(theme, c.tone)) }
                Text(group.label, Type.labelL, theme.text.primary, Modifier.weight(1f, fill = false), maxLines = 1)
                Text("·", Type.labelS, theme.text.tertiary)
                Text(c.status, Type.labelS, inkOf(theme, c.tone), Modifier.weight(1f), maxLines = 1)
                if (group.phases.isNotEmpty()) Icon(if (phase != null) Icons.ChevronDown else Icons.ChevronRight, theme.text.tertiary, size = 12.dp)
            }
            if (c.canStop && c.id.isNotEmpty()) IconButton(theme, Icons.Stop, "Stop workflow ${group.label}", color = theme.status.dangerText, size = 18.dp, onClick = stop)
        }
        if (group.phases.isNotEmpty()) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 12.dp), Arrangement.spacedBy(8.dp)) {
            for (p in group.phases) {
                val count = if (p.tone == RailTone.Working || p.tone == RailTone.Failed) "${p.done}/${p.members.size} " else ""
                Chip(theme, count + p.title, tone = if (p.key == selected) ChipTone.Accent else ChipTone.Plain) { selected = group.next(selected, p.key) }
            }
        }
        if (phase != null) {
            if (phase.members.isEmpty()) Text("No agents yet", Type.labelS, theme.text.tertiary, Modifier.padding(start = 20.dp, end = 16.dp, bottom = 12.dp))
            for (m in phase.members) MemberRow(theme, m) { m.childThreadId?.let { open(AgentCard(m.title, statusOf(m.status), toneOf(m.status), link = "t3-thread://v1/$it")) } }
        }
    }
}

/** A member: dot, title · how it stands, model and effort, what it said or why it failed. */
@Composable
internal fun MemberRow(theme: Theme, m: WorkflowMember, start: Dp = 36.dp, onOpen: () -> Unit) {
    val tone = toneOf(m.status)
    val opens = m.childThreadId != null
    Row(
        Modifier.fillMaxWidth()
            .then(if (opens) Modifier.tap(theme, Press, label = "Open ${m.title}", onClick = onOpen) else Modifier)
            .padding(start = start, end = 16.dp, top = 8.dp, bottom = 10.dp),
        Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.height(18.dp), Alignment.Center) { Dot(dotOf(theme, tone)) }
        Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(m.title, Type.labelM, theme.text.primary, Modifier.weight(1f, fill = false), maxLines = 1)
                Text("·", Type.labelS, theme.text.tertiary)
                Text(statusOf(m.status), Type.labelS, inkOf(theme, tone), maxLines = 1)
            }
            listOfNotNull(m.model, m.effort).joinToString(" · ").takeIf { it.isNotEmpty() }?.let { Text(it, Type.labelS, theme.text.secondary, maxLines = 1) }
            m.detail?.let { Text(it, Type.labelS, if (m.failed) theme.status.dangerText else theme.text.tertiary, maxLines = 2) }
        }
        if (opens) Icon(Icons.ChevronRight, theme.text.tertiary, size = 12.dp)
    }
}

internal fun statusOf(s: ItemStatus) = when (s) {
    ItemStatus.Pending -> "Queued"
    ItemStatus.Completed -> "Completed"
    ItemStatus.Failed -> "Failed"
    ItemStatus.Cancelled -> "Cancelled"
    ItemStatus.Interrupted -> "Interrupted"
    ItemStatus.Idle -> "Idle"
    ItemStatus.Waiting -> "Waiting"
    else -> "Working"
}

internal fun toneOf(s: ItemStatus) = when (s) {
    ItemStatus.Completed -> AgentTone.Completed
    ItemStatus.Failed -> AgentTone.Failed
    ItemStatus.Cancelled, ItemStatus.Interrupted, ItemStatus.Idle -> AgentTone.Stopped
    else -> AgentTone.Working
}
