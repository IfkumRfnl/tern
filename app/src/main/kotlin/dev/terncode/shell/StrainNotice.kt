package dev.terncode.shell

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.page.Choice
import dev.terncode.design.page.choose
import dev.terncode.design.page.confirm
import dev.terncode.calls.at
import dev.terncode.calls.flag
import dev.terncode.calls.items
import dev.terncode.calls.text
import dev.terncode.calls.trouble
import dev.terncode.feature.inbox.model.ThreadKey
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.feature.inbox.model.Strain
import dev.terncode.feature.settings.linksOn
import dev.terncode.nav.Destination
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** One line for all machines on which work stalls. A tap tells more; its cross puts it away until the trouble is over. */
@Composable
internal fun StrainNotice(theme: Theme, app: AppModel) {
    val state by app.inbox.source.state.collectAsState()
    if (state.strains.isEmpty()) return
    val phone = app.phone ?: return
    val prefs by phone.backend.prefs.prefs.collectAsState()
    val now = System.currentTimeMillis()
    val shown = state.strains.mapNotNull { s -> Hidden.left(s, prefs.hiddenStrains, now).let { k -> if (k.isEmpty()) null else s to k } }
    if (shown.isEmpty()) return
    val title = shown.singleOrNull()?.let { (s, kinds) -> titleOf(kinds[0], s.name) } ?: titleOf(shown.map { it.second[0] })
    Row(
        Modifier.padding(horizontal = 12.dp, vertical = 4.dp).fillMaxWidth().tap(theme) { open(app, shown.map { it.first }) }.surface(theme.bg.raised, theme.stroke.strong, Radius.card).padding(start = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Warning, theme.status.warning, size = 18.dp)
        Text(title, Type.labelL, theme.text.primary, Modifier.weight(1f).padding(start = 10.dp), maxLines = 1)
        IconButton(theme, Icons.Close, "Hide", size = 18.dp) { shown.map { it.first }.let { hide(app, it, if (canOutlast(it)) null else tomorrow()) } }
    }
}

private fun titleOf(kind: String, name: String) = when (kind) {
    "memory" -> "$name is low on memory"
    "disk" -> "$name is almost out of disk space"
    "io" -> "Disk I/O waits on $name"
    else -> "$name is overloaded"
}

private fun titleOf(kinds: List<String>) = "${kinds.size} machines " + when (kinds.distinct().singleOrNull()) {
    null -> "need attention"
    "memory" -> "are low on memory"
    "disk" -> "are almost out of disk space"
    "io" -> "have disk I/O waits"
    else -> "are overloaded"
}

private fun open(app: AppModel, all: List<Strain>) {
    val choices = buildList<Choice<() -> Unit>> {
        for (s in all) {
            s.words.forEachIndexed { i, w -> add(Choice({ }, if (i == 0) s.name else "", w, Icons.Warning)) }
            val stops = canForceStop(app, s.environmentId)
            val moves = canMove(app, s.environmentId)
            for (a in s.agents) {
                add(Choice({ if (a.threadId.isNotEmpty()) app.show(Destination.Thread(s.environmentId, a.threadId)) }, a.title, a.usage, Icons.Agents))
                if (moves && a.threadId.isNotEmpty() && isIdle(app, ThreadKey(s.environmentId, a.threadId))) add(Choice({ MoveThread(app, Destination.Thread(s.environmentId, a.threadId)).choose(null) }, "Move ${a.title} to another machine", icon = Icons.Laptop))
                if (stops && a.threadId.isNotEmpty()) add(Choice({ forceStop(app, s.environmentId, a.threadId, a.title) }, "Force stop ${a.title}", icon = Icons.Stop))
            }
        }
        if (canOutlast(all)) add(Choice({ hide(app, all, null) }, "Hide until it is over", icon = Icons.EyeOff))
        add(Choice({ hide(app, all, System.currentTimeMillis() + 3_600_000) }, "Hide for an hour", icon = Icons.EyeOff))
        add(Choice({ hide(app, all, tomorrow()) }, "Hide until tomorrow", icon = Icons.EyeOff))
    }
    app.overlays?.choose("Strained machines", choices, find = false) { it() }
}

/** Only a trouble whose start is known can be told from the next one. */
private fun canOutlast(all: List<Strain>): Boolean = all.all { s -> s.since.values.all { it >= 0 } }

private fun tomorrow(): Long = ZonedDateTime.now().plusDays(1).with(LocalTime.of(6, 0)).withZoneSameInstant(ZoneId.systemDefault()).toInstant().toEpochMilli()

/** T3 HostPressurePill: only where the machine can and the user may. */
private fun canForceStop(app: AppModel, environmentId: String): Boolean {
    val calls = app.phone?.backend?.calls(environmentId) ?: return false
    return calls.config.value.at("environment", "capabilities").flag("threadForceStop") && calls.grants.value.may("orchestration.forceStopThread")
}

/** T3 #46872: moving a heavy thread off, where the machine says what keeps a thread from it. */
private fun canMove(app: AppModel, environmentId: String): Boolean {
    val calls = app.phone?.backend?.calls(environmentId) ?: return false
    val can = calls.config.value.at("environment", "capabilities")
    return can.flag("threadHandoffBlocked") && linksOn(calls) && calls.grants.value.may("threadHandoff.start")
}

/** T3 `threadCanMoveNow`; what only the machine knows it says when it is asked. */
private fun isIdle(app: AppModel, key: ThreadKey): Boolean {
    val t = app.phone?.backend?.inbox?.shell(key) ?: return false
    // Not a thread a linked machine only lends (T3 `linkOriginIsFenced`), nor one whose subagents are still at work.
    val lent = t.linkOrigin?.let { runCatching { it.parse() }.getOrNull() }?.let { it.text("access") != "full-access" && !it.flag("adopted") } == true
    val delegates = t.pendingBackgroundTasks?.let { runCatching { it.parse() }.getOrNull() }.items.any { it.text("kind") == "subagent" }
    return t.archivedAt == null && !lent && t.activeRunId == null && !t.handoffBlocked && !delegates && t.handoff.let { it == null || it.toString().contains("\"failed\"") }
}

/**
 * T3 HostPressureAgentRow: the run is bound when asked, so a run that starts while the question is open is never the one
 * stopped; a thread that never ran is stopped by the thread alone.
 */
private fun forceStop(app: AppModel, environmentId: String, threadId: String, name: String) {
    val backend = app.phone?.backend ?: return
    val shell = backend.inbox.shell(ThreadKey(environmentId, threadId))
    val runId = shell?.latestRunId?.takeIf { shell.latestRunStartedAt != null }
    app.overlays?.confirm("Force stop the agent?", "Force stop kills $name's processes and ends its turn.", "Force stop") {
        app.scope.launch {
            val calls = backend.calls(environmentId)
            val answer = calls.ask("orchestration.forceStopThread", buildJsonObject {
                put("threadId", threadId)
                runId?.let { put("runId", it) }
            })
            if (answer.trouble(calls.name) != null) app.overlays?.toast("Could not force stop the agent")
        }
    }
}

private fun hide(app: AppModel, all: List<Strain>, until: Long?) {
    val prefs = app.phone?.backend?.prefs ?: return
    prefs.change { it.copy(hiddenStrains = Hidden.with(it.hiddenStrains, all, until, System.currentTimeMillis())) }
}

/** `machine|kind|since|until`, [until] 0 when it is hidden for as long as it lasts. */
internal object Hidden {
    fun left(s: Strain, hidden: List<String>, now: Long): List<String> = s.kinds.filter { k ->
        hidden.none { h ->
            val (env, kind, since, until) = h.split('|').takeIf { it.size == 4 } ?: return@none false
            env == s.environmentId && kind == k && (if (until == "0") since == s.since[k].toString() else now < (until.toLongOrNull() ?: 0))
        }
    }

    fun with(hidden: List<String>, all: List<Strain>, until: Long?, now: Long): List<String> {
        val new = all.flatMap { s -> s.kinds.map { k -> "${s.environmentId}|$k|${s.since[k] ?: -1}|${until ?: 0}" } }
        val same = new.mapTo(HashSet()) { it.substringBeforeLast('|').substringBeforeLast('|') }
        return hidden.filter { h -> h.substringBeforeLast('|').substringBeforeLast('|') !in same && h.substringAfterLast('|').toLongOrNull().let { it != null && (it == 0L || it > now) } }.takeLast(20) + new
    }
}
