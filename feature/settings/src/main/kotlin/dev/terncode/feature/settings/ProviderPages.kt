// The sign-in of agents follows T3 Code apps/mobile/src/features/settings/SettingsProviderAccountsRouteScreen.tsx and ClaudeAccounts.tsx,
// source control SourceControlProvidersSection.tsx, at 58a4e59 (MIT, see NOTICE). What is typed as a secret is kept nowhere.
package dev.terncode.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.terncode.calls.Answer
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.Told
import dev.terncode.calls.at
import dev.terncode.calls.fields
import dev.terncode.calls.flag
import dev.terncode.calls.get
import dev.terncode.calls.list
import dev.terncode.calls.maybe
import dev.terncode.calls.text
import dev.terncode.calls.trouble
import dev.terncode.calls.value
import dev.terncode.calls.words
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.CardGroup
import dev.terncode.design.components.HeaderPlace
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.SectionHeader
import dev.terncode.design.components.Text
import dev.terncode.design.components.TextField
import dev.terncode.design.components.Toggle
import dev.terncode.design.components.divider
import dev.terncode.design.icons.BrandIcon
import dev.terncode.design.icons.Brands
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.Choice
import dev.terncode.design.page.Page
import dev.terncode.design.page.PageWords
import dev.terncode.design.page.ask
import dev.terncode.design.page.choose
import dev.terncode.design.page.confirm
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

private const val CLAUDE = "claudeAgent"

/** Who the agents of each machine are signed in as. */
@Composable
fun ProvidersPage(theme: Theme, machines: List<MachineCalls>, connecting: Set<String>, overlays: Overlays, onLink: (String) -> Unit, onBack: () -> Unit) {
    val here = machines.filter { key(it.environmentId) { it.online.collectAsState().value } }
    Page(theme, "Agents and accounts", onBack) {
        if (here.isEmpty()) item { PageWords(theme, if (machines.any { it.environmentId in connecting }) "Loading…" else "No machine is there.") }
        items(here, { it.environmentId }) { m ->
            val config by m.config.collectAsState()
            Column {
                SectionHeader(theme, m.name, place = HeaderPlace.Group)
                CardGroup(theme) {
                    Column {
                        val all = config.list("providers").filter { it.flag("enabled") }
                        all.forEachIndexed { i, p -> Provider(theme, m, p, i > 0, overlays, onLink) }
                        if (all.isEmpty()) PageWords(theme, if (config.isEmpty()) "Loading…" else "No agent is switched on there.")
                    }
                }
                Row(Modifier.padding(16.dp)) {
                    Button(theme, "Add a Claude account", Modifier.fillMaxWidth(), icon = Icons.Plus, small = true) { claude(overlays, m, config, null) }
                }
            }
        }
    }
}

/** An account of Claude is a folder that somebody signed in with, on the machine. */
private fun claude(overlays: Overlays, m: MachineCalls, config: JsonElement, instance: JsonElement?) {
    val id = instance.text("instanceId")
    val own = config["settings"].at("providerInstances")[id.orEmpty()]
    overlays.ask("Claude account", "Name", "Next", start = own.text("displayName").orEmpty(), about = "How it is called in the model picker.", mayBeEmpty = id != null) { name ->
        overlays.ask("Claude account", "Config folder", "Save", start = own.at("config").text("homePath").orEmpty(), about = "The folder on ${m.name} that Claude is signed in with, such as ~/.claude-work.", mayBeEmpty = id != null, exact = true) { folder ->
            val taken = config["settings"].at("providerInstances").fields.keys + CLAUDE
            val base = CLAUDE + "_" + name.lowercase().map { if (it in 'a'..'z' || it in '0'..'9') it else '_' }.joinToString("").replace(Regex("_+"), "_").trim('_').ifEmpty { "account" }
            val newId = id ?: generateSequence(1) { it + 1 }.map { if (it == 1) base else "${base}_$it" }.first { it !in taken }
            val next = buildJsonObject {
                for ((k, v) in own.fields) if (k != "displayName" && k != "config") put(k, v)
                if (own == null) put("driver", CLAUDE)
                if (id == null) put("enabled", true)
                if (name.isNotEmpty()) put("displayName", name)
                val c = own.at("config").fields - "homePath" + (if (folder.isEmpty()) emptyMap() else mapOf("homePath" to JsonPrimitive(folder)))
                if (c.isNotEmpty()) put("config", JsonObject(c))
            }
            mutate(overlays, m, if (id == null) "create" else "upsert", newId, next)
        }
    }
}

private fun mutate(overlays: Overlays, m: MachineCalls, operation: String, instanceId: String, instance: JsonObject?) {
    overlays.launch {
        val answer = m.ask("server.updateSettings", buildJsonObject {
            putJsonObject("patch") { }
            putJsonObject("providerInstanceMutation") {
                put("operation", operation)
                put("instanceId", instanceId)
                instance?.let { put("instance", it) }
            }
        })
        overlays.toast(answer.trouble(m.name) ?: "Saved")
    }
}

@Composable
private fun Provider(theme: Theme, m: MachineCalls, p: JsonElement, divided: Boolean, overlays: Overlays, onLink: (String) -> Unit) {
    val id = p.words("instanceId")
    val isClaude = p.text("driver") == CLAUDE
    val canSignIn = p.at("setup").flag("canAuthenticate") || p.text("driver") == "acpRegistry" && p.flag("installed")
    var state by remember(id) { mutableStateOf<JsonElement?>(null) }
    var trouble by remember(id) { mutableStateOf("") }
    if (canSignIn) LaunchedEffect(m, id) {
        m.follow("provider.auth.subscribe", buildJsonObject { put("instanceId", id) }).collect { if (it is Told.Value) state = it.value }
    }
    val scope = rememberCoroutineScope()
    fun send(method: String, more: JsonObjectBuilder.() -> Unit = {}) {
        scope.launch {
            trouble = m.ask(method, buildJsonObject {
                put("instanceId", id)
                more()
            }, 60_000).trouble(m.name).orEmpty()
        }
    }
    val phase = state.text("phase").orEmpty()
    val active = phase == "starting" || phase == "waiting" || phase == "verifying"
    val signedIn = p.at("auth").text("status") == "authenticated" || p.at("auth").text("status") == "unknown" && phase == "succeeded"
    val status = when {
        active || phase == "failed" || phase == "cancelled" -> state.text("message") ?: "Signing in…"
        !p.flag("installed") -> "Not installed"
        signedIn -> "Signed in" + (p.at("auth").text("email")?.let { " as $it" } ?: "")
        canSignIn -> "Not signed in"
        isClaude -> p.at("auth").text("email") ?: "Signed in on the machine itself"
        else -> "Set up on the machine itself"
    }
    Column(if (divided) Modifier.divider(theme, 16.dp) else Modifier) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            BrandIcon(theme, Brands.of(p.words("driver")), size = 20.dp)
            Column(Modifier.weight(1f)) {
                Text(p.text("displayName") ?: p.words("driver"), Type.bodyM, theme.text.primary)
                Text(status, Type.labelM, theme.text.tertiary)
            }
            val methods = state.list("methods")
            fun start() {
                if (methods.size < 2) send("provider.auth.start") else overlays.choose("Sign in with", methods.map { Choice(it.words("id"), it.words("name"), it.text("description")) }) { send("provider.auth.start") { put("methodId", it) } }
            }
            when {
                active -> Button(theme, "Cancel", small = true) { send("provider.auth.cancel") { put("flowId", state.words("flowId")) } }
                canSignIn && !signedIn && p.flag("installed") -> Button(theme, "Sign in", kind = ButtonKind.Primary, small = true, onClick = ::start)
                canSignIn && signedIn -> IconButton(theme, Icons.More, "Account options") {
                    val removable = if (active || !m.grants.value.may("provider.auth.removeMethod")) emptyList() else methods.filter { it.flag("canRemove") }
                    overlays.choose("Account", listOf(Choice(0, "Change account", icon = Icons.User), Choice(1, "Sign out", icon = Icons.Logout)) + removable.mapIndexed { n, r -> Choice(2 + n, "Remove ${r.words("name")}", icon = Icons.Trash) }) {
                        if (it == 0) start() else if (it >= 2) removable[it - 2].let { r -> overlays.confirm("Remove ${r.words("name")}?", "${m.name} forgets that way of signing in.", "Remove") { send("provider.auth.removeMethod") { put("methodId", r.words("id")) } } }
                        else overlays.confirm("Sign out?", "Threads on ${m.name} that use this sign-in stop. What they said stays.", "Sign out") { send("provider.auth.logout") }
                    }
                }
                isClaude -> IconButton(theme, Icons.More, "Account options") {
                    overlays.choose("Claude account", listOfNotNull(Choice(0, "Edit", icon = Icons.Pencil), if (id == CLAUDE) null else Choice(1, "Remove", icon = Icons.Trash))) {
                        if (it == 0) claude(overlays, m, m.config.value, p)
                        else overlays.confirm("Remove this account?", "It leaves the model picker on ${m.name}. Its folder and its sign-in stay there.", "Remove") { mutate(overlays, m, "remove", id, null) }
                    }
                }
            }
        }
        if (active) Interaction(theme, state, onLink, ::send)
        if (trouble.isNotEmpty()) PageWords(theme, trouble, bad = true)
    }
}

@Composable
private fun Interaction(theme: Theme, state: JsonElement?, onLink: (String) -> Unit, send: (String, JsonObjectBuilder.() -> Unit) -> Unit) {
    val it = state["interaction"]
    val flow = state.words("flowId")
    val type = it.text("type")
    val url = (it.text("url") ?: state.text("authorizationUrl"))?.takeIf { u -> u.startsWith("https://") || u.startsWith("http://") }
    val fields = remember(flow, it.text("id")) { HashMap<String, TextFieldState>() }
    DisposableEffect(flow, it.text("id")) { onDispose { fields.values.forEach { f -> f.clearText() } } }
    fun field(name: String) = fields.getOrPut(name) { TextFieldState() }
    fun respond(body: JsonObjectBuilder.() -> Unit) = send("provider.auth.respond") {
        put("flowId", flow)
        put("interactionId", it.words("id"))
        putJsonObject("response", body)
    }
    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp), Arrangement.spacedBy(8.dp)) {
        if (type == "deviceCode") Text("Enter the code ${it.words("userCode")} on the sign-in page.", Type.bodyM, theme.text.primary)
        url?.let { u -> Button(theme, "Open the sign-in page", Modifier.fillMaxWidth(), icon = Icons.Link, small = true) { onLink(u) } }
        if (type == "browser" && it.flag("requiresConsent")) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(theme, "Decline", Modifier.weight(1f), small = true) { respond { put("type", "browser"); put("action", "decline") } }
            Button(theme, "Accept", Modifier.weight(1f), ButtonKind.Primary, small = true) { respond { put("type", "browser"); put("action", "accept") } }
        }
        if (type == "terminal") {
            Text(it.words("output").replace(Regex("\u001b\\[[0-?]*[ -/]*[@-~]"), "").takeLast(2_000), Type.codeS, theme.text.secondary)
            TextField(theme, field("input"), "Your answer", hidden = true)
            Button(theme, "Send", Modifier.fillMaxWidth(), ButtonKind.Primary, small = true) {
                val typed = field("input").text.toString()
                field("input").clearText()
                respond { put("type", "terminal"); put("data", typed + "\r") }
            }
        }
        if (type == "credentials") {
            val wanted = it.list("fields")
            for (f in wanted) TextField(theme, field(f.words("name")), f.words("label"), hidden = f.maybe("secret") != false)
            Button(theme, "Connect", Modifier.fillMaxWidth(), ButtonKind.Primary, small = true) {
                val typed = wanted.associate { f -> f.words("name") to field(f.words("name")).text.toString() }
                fields.values.forEach { f -> f.clearText() }
                respond { put("type", "credentials"); putJsonObject("values") { typed.forEach { (k, v) -> put(k, v) } } }
            }
        }
        if (url != null && (type == "browser" && it.flag("acceptsCallback") || type == null)) {
            // T3 `callbackKind`: a code is used once and shown to nobody.
            val isCode = it.text("callbackKind") == "code"
            TextField(theme, field("callback"), if (isCode) "Paste the code" else "The localhost address you end at", hidden = isCode)
            Button(theme, "Continue", Modifier.fillMaxWidth(), small = true) {
                val typed = field("callback").text.toString().trim()
                if (isCode) field("callback").clearText()
                if (typed.isNotEmpty()) send("provider.auth.complete") { put("flowId", flow); put("callbackUrl", typed) }
            }
        }
    }
}

/** Below the settings of source control: the hosts each machine knows. */
@Composable
fun SourceHosts(theme: Theme, machines: List<MachineCalls>, overlays: Overlays, onLink: (String) -> Unit) = Column {
    for (m in machines) Hosts(theme, m, overlays, onLink)
}

@Composable
private fun Hosts(theme: Theme, m: MachineCalls, overlays: Overlays, onLink: (String) -> Unit) {
    val online by m.online.collectAsState()
    val config by m.config.collectAsState()
    var again by remember { mutableIntStateOf(0) }
    var found by remember { mutableStateOf<List<JsonElement>?>(null) }
    var trouble by remember { mutableStateOf("") }
    LaunchedEffect(m, online, again) {
        if (!online) return@LaunchedEffect
        val answer = m.ask("server.discoverSourceControl", millis = 60_000)
        trouble = answer.trouble(m.name).orEmpty()
        if (answer is Answer.Given) found = answer.value.list("sourceControlProviders")
    }
    if (!online) return
    SectionHeader(theme, "Hosts on ${m.name}", place = HeaderPlace.Group)
    CardGroup(theme) {
        Column {
            val all = found
            if (all == null) PageWords(theme, trouble.ifEmpty { "Looking…" })
            all?.forEachIndexed { i, item ->
                val kind = item.words("kind")
                val offered = config["settings"].at("offeredSourceControlProviders")[kind].let { (it as? JsonPrimitive)?.content != "false" }
                // T3's mobile app has no switch to hide a host here; its sign-in is what counts.
                SettingRow(theme, item.words("label").ifEmpty { kind }, summary(item) + if (offered) "" else " · not offered", i > 0, onClick = { host(overlays, m, item, onLink) { again++ } }) { }
            }
        }
    }
}

/**
 * T3's device sign-in (SourceControlSignInSection.tsx): the machine asks the host for a code, the user enters it there,
 * and the machine finishes by itself, also when the user has left the app.
 */
private fun signIn(overlays: Overlays, m: MachineCalls, kind: String, host: String, label: String, onLink: (String) -> Unit, done: () -> Unit) = overlays.launch {
    val input = buildJsonObject {
        put("provider", kind)
        put("host", host)
    }
    val started = m.ask("sourceControl.signInStart", input, millis = 30_000)
    val prompt = (started as? Answer.Given)?.value
    if (prompt == null) return@launch overlays.toast(started.trouble(m.name) ?: "The sign-in did not start")
    val code = prompt.words("userCode")
    val where = prompt.words("verificationUri")
    var isOver = false
    overlays.choose(code, listOf(Choice(true, "Open $label", "Enter the code there, then approve T3 Code", Icons.Link), Choice(false, "Cancel", icon = Icons.Close))) { open ->
        if (open) onLink(where) else {
            isOver = true
            overlays.launch { m.ask("sourceControl.signInCancel", input) }
        }
    }
    val finished = m.ask("sourceControl.signInWait", input, millis = 15 * 60_000)
    if (isOver) return@launch
    overlays.toast((finished as? Answer.Given)?.value?.words("account")?.let { "Signed in as $it" } ?: finished.trouble(m.name) ?: "The sign-in did not finish")
    done()
}

/** The whole map goes: the machine keeps the other hosts' sign-ins by their markers. */
private fun signOut(overlays: Overlays, m: MachineCalls, kind: String, host: String, signIns: Map<String, JsonElement>, done: () -> Unit) = overlays.launch {
    val answer = m.ask("server.updateSettings", buildJsonObject {
        putJsonObject("patch") { putJsonObject("sourceControlHosts") { putJsonObject(kind) { put("signIns", JsonObject(signIns + (host to JsonPrimitive("")))) } } }
    })
    overlays.toast(answer.trouble(m.name) ?: "Signed out")
    done()
}

private fun summary(item: JsonElement): String {
    if (item.text("status") != "available") return "Not there. " + item.words("installHint")
    val auth = item["auth"]
    val who = auth.option("account")
    return when (auth.text("status")) {
        "authenticated" -> "Signed in" + (who?.let { " as $it" } ?: "")
        "unauthenticated" -> "Not signed in. Sign in with ${item.text("executable") ?: "its tool"} there, or save a token."
        else -> auth.option("detail") ?: "Could not be checked"
    }
}

/** Effect's Option, as it comes over the wire: the value, null, or an object that holds it. */
private fun JsonElement?.option(name: String): String? = text(name) ?: this[name].text("value")

/** A token is sent to the machine and shown nowhere again. The marks of other tokens keep their values. */
private fun host(overlays: Overlays, m: MachineCalls, item: JsonElement, onLink: (String) -> Unit, done: () -> Unit) {
    val kind = item.words("kind")
    val tokens = m.config.value["settings"].at("sourceControlHosts", kind)["tokens"].fields
    val signIns = m.config.value["settings"].at("sourceControlHosts", kind)["signIns"].fields
    val public = mapOf("github" to "github.com", "gitlab" to "gitlab.com", "bitbucket" to "bitbucket.org", "forgejo" to "codeberg.org", "gitcafe" to "gitcafe.com")[kind].orEmpty()
    val saved = tokens.keys.joinToString(", ").ifEmpty { "none" }
    // T3's app sign-in: offered only where the machine says it is set up for it.
    val app = (item as? JsonObject)?.get("appSignIn")?.let { (it as? JsonPrimitive)?.content == "true" } == true && public.isNotEmpty()
    val signedIn = (signIns[public] as? JsonPrimitive)?.content.orEmpty().isNotEmpty()
    val label = item.words("label").ifEmpty { kind }
    overlays.choose(label, listOfNotNull(
        if (app && (signedIn || m.grants.value.may("sourceControl.signInStart"))) Choice(2, if (signedIn) "Sign out of $label" else "Sign in to $label", if (signedIn) "${m.name} uses it for pull requests" else "With a code, from this phone", if (signedIn) Icons.Logout else Icons.User) else null,
        Choice(0, "Save a token", "Saved for: $saved", Icons.Key),
        if (tokens.isEmpty()) null else Choice(1, "Remove a token", icon = Icons.Trash),
    )) { what ->
        if (what == 2) return@choose if (signedIn) signOut(overlays, m, kind, public, signIns, done) else signIn(overlays, m, kind, public, label, onLink, done)
        fun save(host: String, token: String) = overlays.launch {
            val answer = m.ask("server.updateSettings", buildJsonObject {
                putJsonObject("patch") { putJsonObject("sourceControlHosts") { putJsonObject(kind) { put("tokens", JsonObject(tokens + (host to JsonPrimitive(token)))) } } }
            })
            overlays.toast(answer.trouble(m.name) ?: if (token.isEmpty()) "Removed" else "Saved")
            done()
        }
        if (what == 1) overlays.choose("Remove the token of", tokens.keys.map { Choice(it, it) }) { save(it, "") }
        else overlays.ask("Token", "Host", "Next", start = public) { host ->
            overlays.ask("Token for $host", "Token", "Save", about = "It is sent to ${m.name} and kept there. It needs to read and write pull requests and contents.", hidden = true) { save(host.lowercase(), it) }
        }
    }
}
