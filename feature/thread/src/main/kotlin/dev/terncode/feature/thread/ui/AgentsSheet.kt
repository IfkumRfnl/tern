// The sheet follows T3 Code apps/mobile/src/features/threads/ThreadAgentsSheet.tsx, SubagentRow.tsx and
// SubagentStopButton.tsx at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.feature.thread.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.Text
import dev.terncode.design.icons.AccountBadge
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.overlay.SheetHeader
import dev.terncode.design.overlay.sheetBottom
import dev.terncode.design.page.confirm
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.feature.thread.ThreadHost
import dev.terncode.feature.thread.ThreadModel
import dev.terncode.feature.thread.model.AgentCard
import dev.terncode.feature.thread.model.AgentTone
import dev.terncode.feature.thread.view.ThreadAction
import dev.terncode.markdown.Target
import dev.terncode.markdown.TargetKind

private val RowPress = PressLook(radius = 12.dp)

/** The turn's agents, at work first, as the frame tells them now; or those [of] an earlier turn. A tap opens an agent's thread; Stop asks first. */
internal fun Overlays.openAgents(model: ThreadModel, of: List<AgentCard>? = null, account: (AgentCard) -> AccountBadge? = { null }, open: (AgentCard) -> Unit) {
    lateinit var close: () -> Unit
    val sheet = openSheet("Agents") {
        CompositionLocalProvider(LocalAccounts provides account) {
            AgentsSheet(theme, model, of, this, { card ->
                close()
                open(card)
            })
        }
    }
    close = sheet::close
}

/** The turn's agents, from the thread [host] shows. */
internal fun Overlays.openAgents(model: ThreadModel, host: ThreadHost) =
    openAgents(model, account = host::account) { card -> card.link?.let { host.openMention(Target(TargetKind.THREAD, it, card.title)) } }

@Composable
private fun AgentsSheet(theme: Theme, model: ThreadModel, of: List<AgentCard>?, overlays: Overlays, open: (AgentCard) -> Unit) {
    val frame by model.source.frame.collectAsState()
    // Of an earlier turn: as its cards stand in the thread.
    val roster = of ?: frame.bars.roster
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).sheetBottom(8.dp)) {
        SheetHeader(theme, "Agents")
        if (roster.isEmpty()) {
            Text("No agents in this turn.", Type.bodyM, theme.text.secondary, Modifier.fillMaxWidth().padding(16.dp))
            return@Column
        }
        for ((i, card) in roster.withIndex()) key(card.id.ifEmpty { "$i" }) {
            val group = card.workflow
            if (group != null) WorkflowRow(theme, card, group, open) {
                overlays.confirm("Stop workflow?", "Every running agent in ${group.label} stops.", "Stop") { model.send(ThreadAction.StopAgent(card.id)) }
            } else AgentRow(theme, card, { open(card) }) {
                overlays.confirm("Stop agent?", "Stop ${card.title}?", "Stop") { model.send(ThreadAction.StopAgent(card.id)) }
            }
        }
    }
}

/** `SubagentRow`: dot, title · how it stands, its time, the maker's mark and model, the start of what it said. */
@Composable
private fun AgentRow(theme: Theme, c: AgentCard, onOpen: () -> Unit, onStop: () -> Unit) {
    val line = theme.stroke.subtle
    Row(
        Modifier.fillMaxWidth().drawBehind { drawLine(line, Offset(0f, size.height), Offset(size.width, size.height), 1f) }
            .padding(start = 20.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val openable = c.link != null
        Row(
            Modifier.weight(1f)
                .then(if (openable) Modifier.tap(theme, RowPress, label = "Open ${c.title}", onClick = onOpen) else Modifier.semantics(mergeDescendants = true) { })
                .padding(vertical = 14.dp),
            Arrangement.spacedBy(12.dp),
        ) {
            Box(Modifier.height(20.dp), Alignment.Center) { Dot(dotOf(theme, c.tone)) }
            Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
                Head(theme, c, openable)
                c.model?.let {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Mark(theme, c, theme.bg.overlay)
                        Text(it, Type.labelS, theme.text.secondary, maxLines = 1)
                    }
                }
                c.detail?.let { Text(it, Type.labelS, if (c.tone == AgentTone.Failed) theme.status.dangerText else theme.text.tertiary, maxLines = 3) }
            }
        }
        if (c.canStop && c.id.isNotEmpty()) IconButton(theme, Icons.Stop, "Stop agent ${c.title}", color = theme.status.dangerText, size = 18.dp, onClick = onStop)
    }
}

@Composable
private fun Head(theme: Theme, c: AgentCard, openable: Boolean) {
    Row(Modifier.heightIn(min = 20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(c.title, Type.labelL, theme.text.primary, Modifier.weight(1f, fill = false), maxLines = 1)
            Text("·", Type.labelS, theme.text.tertiary)
            Text(c.status, Type.labelS, inkOf(theme, c.tone), maxLines = 1)
            c.runsOn?.let { Text("on $it", Type.labelS, theme.text.tertiary, Modifier.weight(1f, fill = false), maxLines = 1) }
        }
        if (c.since > 0L) Clock(theme, c.since) else c.took?.let { Text(it, Type.labelS, theme.text.tertiary, maxLines = 1) }
        if (openable) Icon(Icons.ChevronRight, theme.text.tertiary, size = 12.dp)
    }
}
