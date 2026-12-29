package dev.terncode.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.terncode.calls.Answer
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.Told
import dev.terncode.calls.at
import dev.terncode.calls.flag
import dev.terncode.calls.get
import dev.terncode.calls.list
import dev.terncode.calls.long
import dev.terncode.calls.text
import dev.terncode.calls.trouble
import dev.terncode.calls.value
import dev.terncode.calls.words
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.CardGroup
import dev.terncode.design.components.HeaderPlace
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.ListRow
import dev.terncode.design.components.OpensEnd
import dev.terncode.design.components.SectionHeader
import dev.terncode.design.components.Text
import dev.terncode.design.components.Toggle
import dev.terncode.design.components.divider
import dev.terncode.design.icons.BrandIcon
import dev.terncode.design.icons.Brands
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.Page
import dev.terncode.design.page.PageWords
import dev.terncode.design.page.confirm
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A way to a machine. [inUse] now; [canRemove]: another one is left. */
@Immutable
data class RouteRow(val id: String, val name: String, val address: String, val inUse: Boolean)

/** [pinned]: kept at the top of machine pickers (T3 #49354). */
@Immutable
data class MachineRow(val id: String, val name: String, val status: String, val online: Boolean, val routes: List<RouteRow>, val shown: Boolean, val isOn: Boolean = true, val diagnosis: MachineDiagnosis? = null, val trace: String? = null, val pinned: Boolean = false, val pullRoutes: PullRoutes = PullRoutes.Off)

/** Why a machine was not taken off the phone. */
sealed interface MachineStays {
    /** Something that waits would go with it: the user is asked. */
    class WouldLose(val words: String) : MachineStays

    /** It cannot be done now, which the user was told. */
    data object NotNow : MachineStays
}

interface MachinesSource {
    val machines: kotlinx.coroutines.flow.StateFlow<List<MachineRow>>
    fun reconnect(id: String)
    fun show(id: String, on: Boolean)
    fun removeRoute(id: String, routeId: String)

    /** Null when it is off the phone. */
    suspend fun remove(id: String, anyway: Boolean): MachineStays?
    fun add()

    /** T3's pin: on this phone, the machine comes first wherever one is picked. */
    fun pin(id: String, on: Boolean) = Unit

    /** What the machine's source control access may be used for by the others. False when it could not be kept. */
    suspend fun routePulls(id: String, to: PullRoutes): Boolean = false

    /** T3's Enable switch: off, the phone stops connecting to it; it stays listed with its threads. */
    suspend fun switch(id: String, on: Boolean) = Unit
}

@Composable
fun MachinesPage(theme: Theme, source: MachinesSource, onOpen: (String) -> Unit, onLinked: () -> Unit, onBack: () -> Unit, overlays: Overlays? = null) {
    val all by source.machines.collectAsState()
    Page(theme, "Machines", onBack, end = { IconButton(theme, Icons.Plus, "Add a machine", size = 22.dp) { source.add() } }) {
        if (all.isEmpty()) item { PageWords(theme, "No machine yet. Add one with the plus.") }
        // T3 SettingsEnvironmentsRouteScreen: pinned ones in a section of their own, above the others.
        val (pinned, others) = all.partition { it.pinned }
        if (pinned.isNotEmpty()) item("pinned") {
            Column {
                SectionHeader(theme, "Pinned", place = HeaderPlace.Group)
                MachineList(theme, pinned, source, onOpen)
            }
        }
        if (others.isNotEmpty()) item("others") {
            Column {
                if (pinned.isNotEmpty()) SectionHeader(theme, "Other environments", place = HeaderPlace.Group)
                MachineList(theme, others, source, onOpen)
            }
        }
        // Where T3 keeps them too: with the machines, not among the settings.
        if (all.isNotEmpty()) item { CardGroup(theme, Modifier.padding(top = 12.dp)) { ListRow(theme, "Linked machines", icon = Icons.Link, onClick = onLinked) { OpensEnd(theme) } } }
        // One machine alone has nobody to ask.
        if (all.size > 1 && overlays != null) item("routing") { PullRoutingGroup(theme, all, source, overlays) }
    }
}

@Composable
private fun MachineList(theme: Theme, rows: List<MachineRow>, source: MachinesSource, onOpen: (String) -> Unit) = CardGroup(theme) {
    Column {
        rows.forEachIndexed { i, m ->
            ListRow(theme, m.name, if (i > 0) Modifier.divider(theme, 48.dp) else Modifier, Icons.Laptop, m.status, onClick = { onOpen(m.id) }) {
                PinButton(theme, m, source)
                OpensEnd(theme)
            }
        }
    }
}

/** T3's pin button of an environment row: full when pinned, faint when not. */
@Composable
private fun PinButton(theme: Theme, m: MachineRow, source: MachinesSource) =
    IconButton(theme, Icons.Pin, if (m.pinned) "Unpin ${m.name}" else "Pin ${m.name}", size = 15.dp, color = if (m.pinned) theme.text.primary else theme.text.tertiary.copy(alpha = 0.45f)) { source.pin(m.id, !m.pinned) }

/** One machine: how it is reached, its version, its agents. */
@Composable
fun MachinePage(theme: Theme, row: MachineRow, calls: MachineCalls, source: MachinesSource, overlays: Overlays, onLink: (String) -> Unit, onAccess: () -> Unit, onBack: () -> Unit, onAddWay: (() -> Unit)? = null) {
    val config by calls.config.collectAsState()
    val grants by calls.grants.collectAsState()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf("") }
    var words by remember { mutableStateOf("") }
    var target by remember { mutableStateOf<String?>(null) }
    fun run(name: String, job: suspend () -> Unit) {
        if (busy.isNotEmpty()) return
        busy = name
        words = ""
        scope.launch {
            job()
            busy = ""
        }
    }
    val version = config.at("environment").words("serverVersion")
    val can = config.at("environment", "capabilities").text("serverSelfUpdate")
    Page(theme, row.name, onBack, busy = busy.isNotEmpty()) {
        item("link") {
            Column {
                CardGroup(theme) {
                    Column {
                        SettingRow(theme, row.status, if (row.online) "" else "Nothing of it is lost on this phone", false) { if (!row.online && row.isOn) Button(theme, "Reconnect", small = true) { source.reconnect(row.id) } }
                        row.trace?.takeIf { !row.online }?.let { TraceRow(theme, it, overlays) }
                        SettingRow(theme, "Connect", if (row.isOn) "The phone keeps a connection to it" else "Off: it stays listed and is not connected", true) { Toggle(theme, row.isOn, "Connect") { on -> run("switch") { source.switch(row.id, on) } } }
                        SettingRow(theme, "In the inbox", "Its threads are listed", true) { Toggle(theme, row.shown, "In the inbox") { source.show(row.id, it) } }
                        // T3 8623a6c9c: the machine names itself (its settings or its CLI), so there is no phone-only name.
                        SettingRow(theme, "Pin", "Pinned environments come first in environment pickers.", true) { Toggle(theme, row.pinned, "Pin") { source.pin(row.id, it) } }
                    }
                }
            }
        }
        row.diagnosis?.let { d -> item("diagnosis") { DiagnosisCard(theme, row.name, d, overlays) } }
        item("routes") {
            Column {
                SectionHeader(theme, "Ways to it", place = HeaderPlace.Group)
                CardGroup(theme) {
                    Column {
                        row.routes.forEachIndexed { i, r ->
                            SettingRow(theme, r.name, listOf(if (r.inUse) "In use" else "", r.address).filter { it.isNotEmpty() }.joinToString(" · "), i > 0) {
                                if (row.routes.size > 1) IconButton(theme, Icons.Trash, "Remove") { overlays.confirm("Remove this way?", r.address.ifEmpty { r.name }, "Remove") { source.removeRoute(row.id, r.id) } }
                            }
                        }
                        // T3 "Add route": another address is added by pairing it.
                        if (onAddWay != null) SettingRow(theme, "Add a way", "Pair another address of this machine", true, onClick = onAddWay) { Icon(Icons.Plus, theme.text.secondary) }
                        Permissions(theme, row.online, grants)
                    }
                }
            }
        }
        if (words.isNotEmpty()) item("words") { PageWords(theme, words) }
        if (row.online) {
            item("version") {
                Column {
                    SectionHeader(theme, "T3 Code there", place = HeaderPlace.Group)
                    CardGroup(theme) {
                        Column {
                            SettingRow(theme, "Version", version.ifEmpty { "Not known" }, false) {
                                Button(theme, "Check", small = true, enabled = busy.isEmpty()) {
                                    run("check") {
                                        val answer = calls.ask("server.getNpmRelease", buildJsonObject { put("spec", if ("nightly" in version) "nightly" else "latest") })
                                        target = answer.value.text("version")?.takeIf { it != version }
                                        words = answer.trouble(calls.name) ?: if (target == null) "It is up to date." else "Version $target is there."
                                    }
                                }
                            }
                            target?.let { to ->
                                SettingRow(theme, "Update to $to", if (can == null) "Update T3 Code on the machine itself" else if (can == "desktop-managed") "The desktop app closes and starts again" else "T3 starts again and reconnects", true) {
                                    if (can != null && grants.grants("environment:maintain")) Button(theme, "Update", kind = ButtonKind.Primary, small = true, enabled = busy.isEmpty()) {
                                        overlays.confirm("Update ${row.name}?", "T3 Code $to is installed and starts again. Threads that run may be interrupted.", "Update") { run("update") { words = update(calls, to) { words = it } } }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            item("providers") { Providers(theme, config, calls, busy.isEmpty(), ::run) { words = it } }
            item("storage") { DatabaseRow(theme, calls, config, busy.isEmpty(), ::run) { words = it } }
        }
        if (row.online) item("access") {
            Column {
                SectionHeader(theme, "Access", place = HeaderPlace.Group)
                CardGroup(theme) { ListRow(theme, "Who gets in", icon = Icons.Key, sub = "Apps that are signed in, devices that wait, pairing codes", onClick = onAccess) { OpensEnd(theme) } }
            }
        }
        item("remove") {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 20.dp)) {
                Button(theme, "Take it off this phone", Modifier.fillMaxWidth(), ButtonKind.Danger) {
                    overlays.confirm("Take ${row.name} off?", "What this phone keeps of it goes: its threads, its sign-in and drafts. Nothing happens to the machine.", "Take it off") {
                        run("remove") {
                            val stays = source.remove(row.id, anyway = false)
                            if (stays == null) onBack()
                            else if (stays is MachineStays.WouldLose) overlays.confirm("Messages would be lost", stays.words, "Take it off anyway") { run("remove") { if (source.remove(row.id, anyway = true) == null) onBack() } }
                        }
                    }
                }
            }
        }
    }
}

private suspend fun update(calls: MachineCalls, to: String, tell: (String) -> Unit): String {
    tell("Updating…")
    var last = ""
    calls.follow("server.updateServerWithProgress", buildJsonObject { put("targetVersion", to) }, again = false).collect { told ->
        when (told) {
            is Told.Value -> {
                if (told.value.text("type") == "complete") {
                    last = "Updated to $to. It starts again now."
                    // The desktop app has it and waits for this before it closes.
                    told.value["result"].text("desktopUpdateToken")?.let { token ->
                        tell("Starting the desktop app again…")
                        val answer = calls.ask("server.commitDesktopUpdate", buildJsonObject { put("requestId", token) }, 60_000)
                        if (answer is Answer.Refused) last = answer.words
                    }
                } else tell(if (told.value.text("stage") == "installing") "Installing…" else "Downloading…")
            }
            is Told.Refused -> last = told.words
            // It starts again: the connection goes with it.
            Told.Lost -> if (last.isEmpty()) last = "${calls.name} starts again. Look at its version when it is back."
            else -> Unit
        }
    }
    return last.ifEmpty { "It did not say how it went" }
}

@Composable
private fun Providers(theme: Theme, config: JsonElement, calls: MachineCalls, free: Boolean, run: (String, suspend () -> Unit) -> Unit, tell: (String) -> Unit) = Column {
    SectionHeader(theme, "Agents", place = HeaderPlace.Group)
    val grants by calls.grants.collectAsState()
    CardGroup(theme) {
        Column {
            SettingRow(theme, "Look again", "Versions, sign-ins and models", false) {
                if (grants.may("server.refreshProviders")) Button(theme, "Refresh", small = true, enabled = free) {
                    run("refresh") { tell(calls.ask("server.refreshProviders", buildJsonObject { put("refreshModels", true); put("reloadSecrets", true) }, 90_000).trouble(calls.name) ?: "Agents were looked at again.") }
                }
            }
            for (p in config.list("providers").filter { it.flag("enabled") }) {
                val advisory = p["versionAdvisory"]
                val state = p.at("updateState")
                val about = listOf(
                    if (!p.flag("installed")) "Not installed" else p.text("version") ?: "Version not known",
                    if (advisory.text("status") == "behind_latest") "${advisory.words("latestVersion")} is there" else "",
                    state.text("message") ?: state.text("status")?.takeIf { it != "idle" }.orEmpty(),
                    p.text("unavailableReason") ?: p.text("message").orEmpty(),
                ).filter { it.isNotEmpty() }.joinToString(". ")
                Row(Modifier.divider(theme, 16.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 9.dp), Arrangement.spacedBy(12.dp), androidx.compose.ui.Alignment.CenterVertically) {
                    BrandIcon(theme, Brands.of(p.words("driver")), size = 20.dp)
                    Column(Modifier.weight(1f)) {
                        Text(p.text("displayName") ?: p.words("driver"), Type.bodyM, theme.text.primary)
                        Text(about, Type.labelM, theme.text.tertiary)
                    }
                    if (advisory.flag("canUpdate") && advisory.text("status") == "behind_latest") Button(theme, "Update", small = true, enabled = free) {
                        run("provider") { tell(calls.ask("server.updateProvider", buildJsonObject { put("provider", p.words("driver")); put("instanceId", p.words("instanceId")) }, 600_000).trouble(calls.name) ?: "The update is under way.") }
                    }
                }
            }
        }
    }
}

/** How much room T3's data takes there, and what of it can be given back. */
@Composable
private fun DatabaseRow(theme: Theme, calls: MachineCalls, config: JsonElement, free: Boolean, run: (String, suspend () -> Unit) -> Unit, tell: (String) -> Unit) {
    if (!config.at("environment", "capabilities").flag("databaseStorage")) return
    var size by remember { mutableStateOf<JsonElement?>(null) }
    val grants by calls.grants.collectAsState()
    LaunchedEffect(calls) { calls.follow("server.getDatabaseStorage").collect { if (it is Told.Value) size = it.value } }
    val now = size ?: return
    val total = now.long("databaseBytes") ?: return
    val spare = now.long("reclaimableBytes") ?: 0
    Column {
        SectionHeader(theme, "Storage there", place = HeaderPlace.Group)
        CardGroup(theme) {
            SettingRow(theme, "T3's data", bytes(total) + if (spare > 0) ", ${bytes(spare)} of it unused" else "", false) {
                if (spare > 0 && grants.may("server.reclaimDatabaseSpace")) Button(theme, "Give back", small = true, enabled = free) {
                    run("reclaim") {
                        val answer = calls.ask("server.reclaimDatabaseSpace", millis = 600_000)
                        tell(answer.trouble(calls.name) ?: "The unused room was given back.")
                    }
                }
            }
        }
    }
}
