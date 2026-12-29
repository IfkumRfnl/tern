// How a tracker is connected and bound follows T3 Code packages/client-runtime/src/state/issueTrackers.ts and
// apps/mobile/src/features/settings/components/IssueTrackerSection.tsx at a721f863 (MIT, see NOTICE).
package dev.terncode.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.terncode.calls.Answer
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.at
import dev.terncode.calls.fields
import dev.terncode.calls.flag
import dev.terncode.calls.get
import dev.terncode.calls.list
import dev.terncode.calls.text
import dev.terncode.calls.texts
import dev.terncode.calls.trouble
import dev.terncode.calls.value
import dev.terncode.calls.words
import dev.terncode.design.components.CardGroup
import dev.terncode.design.components.HeaderPlace
import dev.terncode.design.components.SectionHeader
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.Choice
import dev.terncode.design.page.PageWords
import dev.terncode.design.page.ask
import dev.terncode.design.page.choose
import dev.terncode.design.page.confirm
import dev.terncode.design.tokens.Theme
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** A project that a tracker can be bound to. */
class TrackedProject(val environmentId: String, val id: String, val name: String)

/** Linear, Jira and the like: what each machine is connected to, and which projects read from it. */
@Composable
fun Trackers(theme: Theme, machines: List<MachineCalls>, projects: List<TrackedProject>, overlays: Overlays, onLink: (String) -> Unit) = Column {
    for (m in machines) Trackers(theme, m, projects.filter { it.environmentId == m.environmentId }, overlays, onLink)
}

@Composable
private fun Trackers(theme: Theme, m: MachineCalls, projects: List<TrackedProject>, overlays: Overlays, onLink: (String) -> Unit) {
    val online by m.online.collectAsState()
    val config by m.config.collectAsState()
    var again by remember { mutableIntStateOf(0) }
    var list by remember { mutableStateOf<JsonElement?>(null) }
    var trouble by remember { mutableStateOf("") }
    if (!online || !config.at("environment", "capabilities").flag("issues")) return
    LaunchedEffect(m, again) {
        val answer = m.ask("issueTrackers.list", millis = 60_000)
        trouble = answer.trouble(m.name).orEmpty()
        if (answer is Answer.Given) list = answer.value
    }
    val first = list.list("trackers")
    if (first.isEmpty() && trouble.isEmpty()) return
    SectionHeader(theme, "Issue trackers on ${m.name}", place = HeaderPlace.Group)
    CardGroup(theme) {
        Column {
            if (first.isEmpty()) PageWords(theme, trouble, bad = true)
            val all = first.flatMap { t -> listOf(t) + list.list("accounts").filter { it.text("tracker") == t.text("tracker") } }
            val bindings = list["bindings"].fields + list["accountBindings"].fields
            all.forEachIndexed { i, t ->
                val here = bindings.count { isOf(it.value, t) }
                val name = t.words("displayName") + (t.text("workspace")?.let { " · $it" } ?: "")
                val about = when {
                    !t.flag("connected") -> "Not connected"
                    t.text("account") == null -> t.text("detail") ?: "What was saved was refused"
                    here == 0 -> "${t.words("account")} · no project reads from it"
                    else -> "${t.words("account")} · $here project${if (here == 1) "" else "s"}"
                }
                SettingRow(theme, name, about, i > 0, onClick = { open(overlays, m, t, bindings, projects, onLink) { again++ } }) { }
            }
        }
    }
}

private fun isOf(binding: JsonElement, t: JsonElement) = binding.text("tracker") == t.text("tracker") && binding.text("accountId") == t.text("accountId")

private fun open(overlays: Overlays, m: MachineCalls, t: JsonElement, bindings: Map<String, JsonElement>, projects: List<TrackedProject>, onLink: (String) -> Unit, done: () -> Unit) {
    val name = t.words("displayName")
    val credential = t["credential"]
    // T3: a pairing that may not change settings sees the trackers and cannot change them.
    val canEdit = m.grants.value.may("issueTrackers.connect")
    val choices = buildList {
        if (!canEdit) Unit
        else if (t.flag("connected")) {
            if (t.text("account") != null) add(Choice(0, "Projects", "Which ${t.words("scopeNoun")}s each project's issues come from", Icons.Folder))
            add(Choice(1, "Replace the ${credential.words("label")}", icon = Icons.Key))
            if (m.config.value.at("environment", "capabilities").flag("issueTrackerAccounts")) add(Choice(2, "Add an account", icon = Icons.Plus))
            add(Choice(3, "Disconnect", "Its projects read from it no more", Icons.Trash))
        } else add(Choice(1, "Connect", "With ${credential.words("label")}", Icons.Key))
        if (credential.text("helpUrl")?.startsWith("https://") == true) add(Choice(4, "Make a ${credential.words("label")}", "On ${name}'s page", Icons.Link))
    }
    overlays.choose(name, choices) {
        when (it) {
            0 -> bind(overlays, m, t, bindings, projects, done)
            1 -> connect(overlays, m, t, adds = false, done)
            2 -> connect(overlays, m, t, adds = true, done)
            3 -> overlays.confirm("Disconnect $name?", "${m.name} forgets the ${credential.words("label")}, and no project reads its issues any more.", "Disconnect") { send(overlays, m, t, null, emptyMap(), false, done) }
            else -> onLink(credential.words("helpUrl"))
        }
    }
}

/** What the tracker wants besides the secret is asked first, one after the other. The secret goes to the machine and is kept nowhere here. */
private fun connect(overlays: Overlays, m: MachineCalls, t: JsonElement, adds: Boolean, done: () -> Unit) {
    val fields = t["credential"].list("fields")
    val values = LinkedHashMap<String, String>()
    fun secret() = overlays.ask(t.words("displayName"), t["credential"].words("label"), "Connect", about = "It is sent to ${m.name} and kept there.", hidden = true) { send(overlays, m, t, it.trim(), values, adds, done) }
    fun next(i: Int) {
        val f = fields.getOrNull(i) ?: return secret()
        val before = if (adds) "" else t["fields"].words(f.words("key"))
        overlays.ask(t.words("displayName"), f.words("label"), "Next", start = before, about = f.text("placeholder").orEmpty()) {
            values[f.words("key")] = it.trim()
            next(i + 1)
        }
    }
    next(0)
}

private fun send(overlays: Overlays, m: MachineCalls, t: JsonElement, token: String?, fields: Map<String, String>, adds: Boolean, done: () -> Unit) = overlays.launch {
    if (token != null) overlays.toast("Connecting…")
    val answer = m.ask("issueTrackers.connect", buildJsonObject {
        put("tracker", t.words("tracker"))
        put("token", token?.let(::JsonPrimitive) ?: JsonNull)
        if (adds) put("addAccount", true) else t.text("accountId")?.let { put("accountId", it) }
        if (token != null && fields.isNotEmpty()) putJsonObject("fields") { fields.forEach { (k, v) -> put(k, v) } }
    }, 60_000)
    overlays.toast(answer.trouble(m.name) ?: if (token == null) "Disconnected" else "Connected")
    done()
}

private fun bind(overlays: Overlays, m: MachineCalls, t: JsonElement, bindings: Map<String, JsonElement>, projects: List<TrackedProject>, done: () -> Unit) {
    if (projects.isEmpty()) return overlays.toast("${m.name} has no projects")
    overlays.choose("Issues of ${t.words("displayName")} for", projects.map { p ->
        val bound = scopesOf(bindings[p.id], t)
        Choice(p, p.name, bound.joinToString(", ") { nameOf(t, it) }.ifEmpty { null }, Icons.Folder)
    }) { p -> scopes(overlays, m, t, p, scopesOf(bindings[p.id], t), done) }
}

private fun scopesOf(binding: JsonElement?, t: JsonElement): List<String> = binding?.takeIf { isOf(it, t) }?.let { listOf(it.words("scope")) + it.texts("additionalScopes") }.orEmpty()

private fun nameOf(t: JsonElement, key: String) = t.list("scopes").firstOrNull { it.text("key") == key }?.words("name") ?: key

/** The first one is where agents file new issues. */
private fun scopes(overlays: Overlays, m: MachineCalls, t: JsonElement, p: TrackedProject, bound: List<String>, done: () -> Unit) {
    val offered = t.list("scopes").map { it.words("key") }
    val all = bound + (offered - bound.toSet())
    if (all.isEmpty()) return overlays.toast("This account reads no ${t.words("scopeNoun")}")
    val choices = all.map { Choice(it, nameOf(t, it), if (it == bound.firstOrNull()) "New issues are filed here" else null, selected = it in bound) }
    overlays.choose("${p.name}: ${t.words("scopeNoun")}s", choices) { key ->
        val next = if (key in bound) bound - key else bound + key
        overlays.launch {
            val answer = m.ask("issueTrackers.bindProject", buildJsonObject {
                put("projectId", p.id)
                if (next.isEmpty()) {
                    put("binding", JsonNull)
                    t.text("accountId")?.let { put("accountId", it) }
                } else putJsonObject("binding") { binding(t, next) }
            })
            val no = answer.trouble(m.name)
            overlays.toast(no ?: if (next.isEmpty()) "${p.name} reads no issues from it" else "${p.name}: ${next.joinToString(", ") { nameOf(t, it) }}")
            done()
        }
    }
}

private fun JsonObjectBuilder.binding(t: JsonElement, scopes: List<String>) {
    put("tracker", t.words("tracker"))
    t.text("accountId")?.let { put("accountId", it) }
    put("scope", scopes.first())
    if (scopes.size > 1) putJsonArray("additionalScopes") { scopes.drop(1).forEach { add(JsonPrimitive(it)) } }
}
