// Follows T3 Code apps/mobile/src/features/settings/SettingsToolsRouteScreen.tsx at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.settings.tools

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.terncode.calls.Answer
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.fields
import dev.terncode.calls.flag
import dev.terncode.calls.get
import dev.terncode.calls.list
import dev.terncode.calls.text
import dev.terncode.calls.texts
import dev.terncode.calls.trouble
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.CardGroup
import dev.terncode.design.components.HeaderPlace
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.SectionHeader
import dev.terncode.design.components.Text
import dev.terncode.design.components.Toggle
import dev.terncode.design.components.divider
import dev.terncode.design.icons.IconShape
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.Choice
import dev.terncode.design.page.Page
import dev.terncode.design.page.PageWords
import dev.terncode.design.page.choose
import dev.terncode.design.page.confirm
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.feature.settings.ScopeChip
import dev.terncode.feature.settings.ServerSettings
import dev.terncode.feature.settings.isManaged
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** Each machine's MCP servers with the sign-ins T3 holds for them, and those its agents load from their own configs. */
@Composable
fun ToolsPage(theme: Theme, model: ServerSettings, overlays: Overlays, onLink: (String) -> Unit, onLabs: () -> Unit, onThread: (machine: String, thread: String) -> Unit, onBack: () -> Unit) {
    LaunchedEffect(model) { model.shown() }
    DisposableEffect(model) { onDispose { model.rest() } }
    Page(theme, "Tools", onBack, busy = model.busy) {
        item("scope") { ScopeChip(theme, model, overlays, projects = true) }
        val here = model.targets
        if (here.isEmpty()) item("away") { PageWords(theme, if (model.isPending) "Loading…" else if (model.environmentId == null) "No machine is there." else "${model.title} is not there.") }
        items(here, { it.first.environmentId }) { (m, config) ->
            val p = model.project
            val tools = remember(m, p?.id) { Tools(m, p?.id, overlays, onLink) }
            tools.config = config
            MachineTools(theme, tools, if (here.size > 1) m.name else "", p?.name, onLabs) { onThread(m.environmentId, it) }
        }
    }
}

/** What one machine was asked, and what can be done there. */
@Stable
internal class Tools(val m: MachineCalls, val projectId: String?, val overlays: Overlays, private val onLink: (String) -> Unit) {
    var config by mutableStateOf<JsonObject>(m.config.value)
    var busy by mutableStateOf(false)
        private set

    /** Asks again. */
    var round by mutableIntStateOf(0)
        private set

    /** A server that was just added at an address: signed in as soon as its row offers that. */
    var signInNext by mutableStateOf<String?>(null)
    val settings: JsonElement? get() = config["settings"]
    val managedBy: String get() = "Managed by ${config["managedPolicy"].text("organization") ?: "your organization"}"

    fun again() {
        round++
    }

    fun run(work: suspend () -> String?) {
        if (busy) return
        busy = true
        overlays.launch {
            try {
                work()?.let(overlays::toast)
                round++
            } finally {
                busy = false
            }
        }
    }

    fun signIn(target: McpTarget) = overlays.mcpSignIn(m, target, onLink) { round++ }

    fun remove(name: String, source: McpSource, where: String?) =
        overlays.confirm("Remove $name?", listOfNotNull(where, removeWords(source)).joinToString("\n"), "Remove") { run { removeServer(m, name, source) } }

    fun form(mode: McpMode) = overlays.mcpForm(m, mode) { name, config ->
        if (config["transport"].text("type") == "http") signInNext = name
        round++
    }
}

private class Act(val label: String, val icon: IconShape, val first: Boolean = false, val danger: Boolean = false, val run: () -> Unit)

@Composable
private fun MachineTools(theme: Theme, tools: Tools, of: String, project: String?, onLabs: () -> Unit, onThread: (String) -> Unit) = Column {
    val m = tools.m
    val grants by m.grants.collectAsState()
    val manages = grants.may("mcpGateway.signIn.start")
    val writes = grants.grants("settings:write")
    val settings = tools.settings
    // The machine's servers are for all projects: like other such settings, they are not changed from within one.
    val edits = manages && writes && project == null
    fun titled(title: String) = if (of.isEmpty()) title else "$title · $of"
    if (manages) {
        val failures = remember(tools.config, tools.projectId) { failuresOf(tools.config, tools.projectId) }
        if (failures.isNotEmpty()) {
            SectionHeader(theme, titled("Needs attention"), place = HeaderPlace.Group)
            CardGroup(theme) { Column { failures.forEachIndexed { i, f -> Failure(theme, tools, f, i > 0, if (f.definedBy == "project") writes else edits, onThread) } } }
        }
    }
    if (tools.projectId != null) {
        val own = remember(settings, tools.projectId) { projectServers(settings, tools.projectId) }
        if (own.isNotEmpty()) Servers(theme, tools, titled("$project's servers"), own, tools.projectId, manages, manages && writes, "Only agents working in this project get these.", null, onLabs)
    }
    val why = if (manages && !writes) "This connection may not change settings there." else if (manages && project != null) "These servers are for the whole machine. Choose it above to change them." else ""
    Servers(theme, tools, titled("MCP servers"), settings["mcpServers"].fields, null, manages, edits, why, if (edits && !isManaged(tools.config, "mcpServers")) ({ tools.form(McpMode.Add) }) else null, onLabs)
    if (manages) Found(theme, tools, titled("Found in your agents"), writes && project == null, edits)
}

@Composable
private fun Failure(theme: Theme, tools: Tools, f: McpFailure, divided: Boolean, removes: Boolean, onThread: (String) -> Unit) {
    val source = sourceOf(tools.settings, f)
    val locked = source != null && isManaged(tools.config, f.settingPath)
    val acts = buildList {
        if (f.threadId != null && f.providerThreadId != null) {
            add(Act("Sign in", Icons.Key, first = true) { tools.signIn(McpTarget.OfThread(f.name, f.threadId, f.providerThreadId)) })
            add(Act("Open thread", Icons.Thought) { onThread(f.threadId) })
        }
        if (source != null && removes && !locked) add(Act("Remove", Icons.Trash, danger = true) { tools.remove(f.name, source, null) })
    }
    ToolRow(theme, tools, f.name, if (f.threadId != null) "${f.provider} needs a sign-in" else "Failed to start in ${f.provider}", if (locked) tools.managedBy else "", divided, acts, mono = false)
}

/** [add] null: servers cannot be added here. */
@Composable
private fun Servers(theme: Theme, tools: Tools, title: String, configs: Map<String, JsonElement>, projectId: String?, manages: Boolean, edits: Boolean, about: String, add: (() -> Unit)?, onLabs: () -> Unit) {
    var found by remember(tools, projectId) { mutableStateOf<List<McpServer>?>(null) }
    var enabled by remember(tools, projectId) { mutableStateOf(true) }
    var isOfOthers by remember(tools, projectId) { mutableStateOf(false) }
    var asking by remember(tools, projectId) { mutableStateOf(true) }
    var trouble by remember(tools, projectId) { mutableStateOf("") }
    LaunchedEffect(tools, projectId, configs, tools.settings.flag("mcpGatewayEnabled"), tools.round) {
        asking = true
        val answer = tools.m.ask("mcpGateway.servers", buildJsonObject { projectId?.let { put("projectId", it) } }, 60_000)
        trouble = answer.trouble(tools.m.name).orEmpty()
        if (answer is Answer.Given) {
            enabled = answer.value.flag("enabled")
            // An older machine does not know of projects and lists its own servers, which stand below anyway.
            isOfOthers = projectId != null && answer.value.text("projectId") != projectId
            found = answer.value.list("servers").map(::McpServer).sortedWith(McpServer.ORDER)
        }
        asking = false
    }
    val next = tools.signInNext
    if (projectId == null && next != null) LaunchedEffect(found, next) {
        val row = found?.firstOrNull { it.name == next } ?: return@LaunchedEffect
        tools.signInNext = null
        if (row.offersSignIn && manages) tools.signIn(McpTarget.Gateway(next))
    }
    val all = found
    if (projectId != null && (isOfOthers || all?.isEmpty() == true)) return
    if (all.isNullOrEmpty()) {
        SectionHeader(theme, title, place = HeaderPlace.Group)
        CardGroup(theme) {
            if (all != null) PageWords(theme, if (manages) "No MCP servers. Add one here, or from the servers your agents use below." else "No MCP servers on this machine.")
            else if (trouble.isEmpty()) PageWords(theme, "Checking your MCP servers…")
            else Column {
                PageWords(theme, trouble, bad = true)
                Button(theme, "Try again", Modifier.padding(start = 16.dp, bottom = 12.dp), small = true, enabled = !asking) { tools.again() }
            }
        }
    } else {
        val groups = all.groupBy { it.group }
        val named = groups.size > 1 || groups.keys.first() != McpGroup.Other
        groups.entries.forEachIndexed { g, (group, servers) ->
            SectionHeader(theme, if (!named) title else if (g == 0) "$title · ${group.title}" else group.title, place = HeaderPlace.Group)
            CardGroup(theme) { Column { servers.forEachIndexed { i, s -> Server(theme, tools, s, configs[s.name], projectId, manages, edits, asking, i > 0) } } }
        }
    }
    val off = if (all == null) "" else gatewayOffWords(enabled, all)
    val words = listOf(about, off).filter { it.isNotEmpty() }.joinToString("\n")
    if (words.isNotEmpty()) PageWords(theme, words)
    if (add != null || off.isNotEmpty()) Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
        if (add != null) Button(theme, "Add server", icon = Icons.Plus, small = true, onClick = add)
        if (off.isNotEmpty()) Button(theme, "Open Labs", icon = Icons.Bolt, small = true, onClick = onLabs)
    }
}

@Composable
private fun Server(theme: Theme, tools: Tools, s: McpServer, config: JsonElement?, projectId: String?, manages: Boolean, edits: Boolean, asking: Boolean, divided: Boolean) {
    val m = tools.m
    val locked = isManaged(tools.config, if (projectId == null) "mcpServers.${s.name}" else "projectSettingsOverrides.$projectId.mcpServers.${s.name}")
    val may = edits && !locked && config != null
    val acts = if (!manages) emptyList() else buildList {
        if (s.signIn == "signed-in") add(Act("Sign out", Icons.Logout) { tools.run { signOut(m, s.name, projectId) } })
        else if (s.offersSignIn) add(Act("Sign in", Icons.Key, first = true) { tools.signIn(McpTarget.Gateway(s.name, projectId)) })
        else if (s.isUnreachable) add(Act(if (asking) "Checking…" else "Check again", Icons.Refresh, first = true) { if (!asking) tools.again() })
        if (may && projectId == null && (config["enabled"] as? JsonPrimitive)?.contentOrNull == "false") add(Act("Turn on", Icons.Check, first = true) {
            tools.run { patch(m) { putJsonObject("mcpServers") { put(s.name, JsonObject(config.fields + ("enabled" to JsonPrimitive(true)))) } } }
        })
        if (may) add(Act("Remove", Icons.Trash, danger = true) { tools.remove(s.name, McpSource.T3(config["transport"] ?: return@Act, projectId), null) })
    }
    val open = if (may && projectId == null && !tools.busy) ({ tools.form(McpMode.Edit(s.name, config)) }) else null
    ToolRow(theme, tools, s.name, s.summary, listOf(noteOf(s, config, projectId != null), if (locked) tools.managedBy else "").filter { it.isNotEmpty() }.joinToString("\n"), divided, acts, s.unavailable == "turned-off", onClick = open)
    if (projectId == null && manages) Startup(theme, tools, s.name, startsAlways(tools.settings, s.name, config["transport"], null), edits && !locked)
}

/** A command server that Claude starts with every session, instead of at its first use. */
@Composable
private fun Startup(theme: Theme, tools: Tools, name: String, on: Boolean?, may: Boolean) {
    if (on == null) return
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Start with every Claude session", Type.labelM, theme.text.secondary, Modifier.weight(1f))
        Toggle(theme, on, "$name, start with every Claude session", enabled = may && !tools.busy && !isManaged(tools.config, "eagerMcpServers")) { to ->
            tools.run {
                patch(tools.m) {
                    putJsonObject("setMcpServerEager") {
                        put("name", name)
                        put("eager", to)
                    }
                }
            }
        }
    }
}

@Composable
private fun Found(theme: Theme, tools: Tools, title: String, switches: Boolean, adds: Boolean) {
    var found by remember(tools) { mutableStateOf<List<AgentServer>?>(null) }
    var trouble by remember(tools) { mutableStateOf("") }
    var agent by remember(tools) { mutableStateOf<String?>(null) }
    LaunchedEffect(tools, tools.round) {
        val answer = tools.m.ask("tools.agentMcpServers", millis = 60_000)
        trouble = answer.trouble(tools.m.name).orEmpty()
        if (answer is Answer.Given) found = answer.value.list("servers").map(::AgentServer)
    }
    val settings = tools.settings
    val configs = settings["mcpServers"].fields
    val all = found
    val agents = remember(all) { all.orEmpty().flatMap { it.sources }.associate { it.text("driver") to it.text("agent").orEmpty() } }
    val only = agent.takeIf { it in agents }
    val shown = remember(all, configs, only) { sortAgentServers(all.orEmpty().filter { s -> only == null || s.sources.any { it.text("driver") == only } }, configs) }
    // One that is off can come from a file that T3 does not read, such as a plugin's.
    val unlisted = if (only != null) emptyList() else settings.texts("disabledAgentMcpServers").filter { name -> isAgentServerOff(settings, name) && all.orEmpty().none { it.name == name } }
    val locksOff = isManaged(tools.config, "disabledAgentMcpServers")
    fun turnOn(name: String) = if (switches && !locksOff) listOf(Act("Turn on", Icons.Check, first = true) { tools.run { switchAgentServer(tools.m, name, off = false) } }) else emptyList()
    Row(verticalAlignment = Alignment.CenterVertically) {
        SectionHeader(theme, title, Modifier.weight(1f), place = HeaderPlace.Group)
        if (agents.size > 1) Button(theme, only?.let(agents::get) ?: "All agents", Modifier.padding(end = 16.dp, top = 8.dp), ButtonKind.Quiet, Icons.Funnel, small = true) {
            tools.overlays.choose("Show servers from", listOf(Choice<String?>(null, "All agents", selected = only == null)) + agents.map { (driver, name) -> Choice(driver, name, selected = only == driver) }) { agent = it }
        }
    }
    CardGroup(theme) {
        Column {
            if (all == null) {
                PageWords(theme, trouble.ifEmpty { "Reading your agents' configs…" }, bad = trouble.isNotEmpty())
                if (trouble.isNotEmpty()) Button(theme, "Try again", Modifier.padding(start = 16.dp, bottom = 12.dp), small = true) { tools.again() }
            } else if (shown.isEmpty() && unlisted.isEmpty()) PageWords(theme, "No MCP servers found in your agents' configs.")
            shown.forEachIndexed { i, s ->
                val isAdded = isInT3(s, configs)
                val isOff = isAgentServerOff(settings, s.name)
                val state = if (isOff) "" else if (isAdded) "Added" else if (s.transport == null) "Unsupported" else ""
                val acts = if (isOff) turnOn(s.name) else if (!adds || isAdded || s.transport == null || isManaged(tools.config, "mcpServers")) emptyList()
                else listOf(Act("Add", Icons.Plus, first = true) { tools.form(McpMode.Import(suggestName(s.name, configs.keys), s)) })
                ToolRow(theme, tools, s.name, if (s.transport != null) summaryOf(s.transport) else if (s.isSse) "SSE transport" else "", s.from, i > 0, acts, isAdded || isOff || s.transport == null, state = state)
                if (!isAdded) Startup(theme, tools, s.name, startsAlways(settings, s.name, s.transport, s.sources), adds && !isOff)
            }
            unlisted.forEachIndexed { i, name -> ToolRow(theme, tools, name, "", "", i > 0 || shown.isNotEmpty(), turnOn(name), true) }
        }
    }
    PageWords(theme, "Servers from your agents' own configs. Adding one copies it to T3 Code without changing their files." + if (locksOff) "\n${tools.managedBy}" else "")
}

/** What a row needs now is a button, the rest is behind the three dots. */
@Composable
private fun ToolRow(theme: Theme, tools: Tools, title: String, detail: String, note: String, divided: Boolean, acts: List<Act>, dim: Boolean = false, state: String = "", mono: Boolean = true, onClick: (() -> Unit)? = null) {
    val line = if (divided) Modifier.divider(theme, 16.dp) else Modifier
    Row(
        (if (onClick == null) line else line.tap(theme, onClick = onClick)).fillMaxWidth().defaultMinSize(minHeight = 56.dp).padding(start = 16.dp, top = 8.dp, end = 8.dp, bottom = 8.dp),
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, Type.bodyM, if (dim) theme.text.tertiary else theme.text.primary, maxLines = 1)
            if (detail.isNotEmpty()) Text(detail, if (mono) Type.codeS else Type.labelM, theme.text.secondary, maxLines = 2)
            if (note.isNotEmpty()) Text(note, Type.labelM, theme.text.tertiary)
        }
        if (state.isNotEmpty()) Text(state, Type.labelM, theme.text.tertiary, maxLines = 1)
        val now = acts.firstOrNull { it.first }
        val rest = acts.filter { it !== now }
        if (now != null) Button(theme, now.label, small = true, enabled = !tools.busy, onClick = now.run)
        if (rest.isNotEmpty()) IconButton(theme, Icons.More, "Actions for $title") {
            tools.overlays.choose(title, rest.map { Choice(it, it.label, icon = it.icon, danger = it.danger) }) { if (!tools.busy) it.run() }
        }
    }
}
