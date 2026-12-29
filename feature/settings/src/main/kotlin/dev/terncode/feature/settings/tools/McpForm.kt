// Follows T3 Code apps/mobile/src/features/settings/McpServerSheet.tsx at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.settings.tools

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.fields
import dev.terncode.calls.get
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.HairlineProgress
import dev.terncode.design.components.HeaderPlace
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.SectionHeader
import dev.terncode.design.components.Segment
import dev.terncode.design.components.Segmented
import dev.terncode.design.components.Text
import dev.terncode.design.components.TextArea
import dev.terncode.design.components.TextField
import dev.terncode.design.components.Toggle
import dev.terncode.design.components.TopBar
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.PageWords
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

@Stable
private class VariableForm(v: McpVariable) {
    val id = v.id
    val savedAs = v.savedAs
    val name = TextFieldState(v.name)
    val value = TextFieldState(v.value)
    var sensitive by mutableStateOf(v.sensitive)
    fun said() = McpVariable(id, name.text.toString(), value.text.toString(), sensitive, savedAs)
}

@Stable
private class McpForm(private val from: McpDraft) {
    var http by mutableStateOf(from.http)
    var manual by mutableStateOf(from.manual)
    val name = TextFieldState(from.name)
    val command = TextFieldState(from.command)
    val args = TextFieldState(from.args)
    val url = TextFieldState(from.url)
    val clientId = TextFieldState(from.clientId)
    val clientSecret = TextFieldState(from.clientSecret)
    val issuer = TextFieldState(from.issuer)
    val tokenEndpoint = TextFieldState(from.tokenEndpoint)
    val secretSaved = from.secretSaved
    val variables = mutableStateListOf<VariableForm>().apply { addAll(from.variables.map(::VariableForm)) }
    private var next = from.variables.size

    fun add() = variables.add(VariableForm(McpVariable(next++, "", "", sensitive = true)))

    fun said() = McpDraft(
        name.said, http, command.said, args.said, from.savedArgs, url.said, variables.map { it.said() }.filter { !it.isBlank },
        manual, clientId.said, clientSecret.said, secretSaved, issuer.said, tokenEndpoint.said,
    )
}

private val TextFieldState.said: String get() = text.toString()
private val Verbatim = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false)
private val Web = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Uri)

/** Adds, edits or takes over a server that every agent on [m] gets. [added]: its name and config, when it is new. */
internal fun Overlays.mcpForm(m: MachineCalls, mode: McpMode, added: (String, JsonObject) -> Unit) {
    val title = when (mode) {
        McpMode.Add -> "Add an MCP server"
        is McpMode.Edit -> "Edit ${mode.name}"
        is McpMode.Import -> "Add ${mode.server.name} to T3 Code"
    }
    openSheet(title, cover = true) { sheet ->
        Form(theme, m, title, mode, sheet::close) { done ->
            sheet.close()
            if (mode !is McpMode.Edit) added(done.name, done.config)
        }
    }
}

@Composable
private fun Form(theme: Theme, m: MachineCalls, title: String, mode: McpMode, onBack: () -> Unit, done: (McpSaved.Done) -> Unit) {
    val form = remember { McpForm(when (mode) {
        McpMode.Add -> McpDraft()
        is McpMode.Edit -> draftOf(mode.name, mode.saved["transport"])
        is McpMode.Import -> draftOf(mode.name, mode.server.transport)
    }) }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var tried by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var trouble by remember { mutableStateOf("") }
    fun taken() = m.config.value["settings"]["mcpServers"].fields.keys - setOfNotNull((mode as? McpMode.Edit)?.name)
    val problem by remember { derivedStateOf { if (tried) problemOf(form.said(), taken()) else null } }
    fun save() {
        if (saving) return
        tried = true
        focus.clearFocus()
        val draft = form.said()
        if (problemOf(draft, taken()) != null) return
        saving = true
        trouble = ""
        scope.launch {
            try {
                when (val saved = saveServer(m, mode, draft)) {
                    is McpSaved.Done -> done(saved)
                    is McpSaved.Failed -> trouble = saved.words
                    McpSaved.Gone -> trouble = "This MCP server no longer exists."
                }
            } finally {
                saving = false
            }
        }
    }
    val scroll = rememberScrollState()
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.navigationBars).union(WindowInsets.ime))) {
        TopBar(theme, title, line = { scroll.value > 0 }, onBack = onBack)
        HairlineProgress(theme, saving)
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll).padding(start = 16.dp, end = 16.dp, bottom = 16.dp), Arrangement.spacedBy(10.dp)) {
            if (mode == McpMode.Add) Segmented(theme, Kinds, if (form.http) 1 else 0, "How T3 Code reaches it") { form.http = it == 1 }
            if (mode !is McpMode.Edit) TextField(theme, form.name, "Name", placeholder = "Name, such as my-server", error = problem?.part == McpPart.Server, keyboard = Verbatim)
            if (form.http) TextField(theme, form.url, "URL", placeholder = "https://", keyboard = Web) else {
                TextField(theme, form.command, "Command", placeholder = "Command, such as npx", keyboard = Verbatim)
                TextArea(theme, form.args, "Arguments", placeholder = "Arguments, one per line", min = 72.dp, style = Type.codeBlock)
            }
            Said(theme, problem, McpPart.Server)
            Text(if (mode is McpMode.Import) "Every agent gets it from T3 Code. The agent's own config stays as it is." else "Every agent on ${m.name} gets it.", Type.labelM, theme.text.tertiary)
            if (mode is McpMode.Import && mode.server.dropped.isNotEmpty()) Text("T3 Code doesn't keep these settings: ${mode.server.dropped.joinToString(", ")}.", Type.labelM, theme.text.tertiary)
            Variables(theme, form, problem)
            if (form.http) Client(theme, form, problem)
        }
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            if (trouble.isNotEmpty()) PageWords(theme, trouble, bad = true)
            Button(theme, if (mode is McpMode.Edit) "Save" else "Add server", Modifier.fillMaxWidth(), ButtonKind.Primary, enabled = !saving, onClick = ::save)
        }
    }
}

private val Kinds = listOf(Segment("Command"), Segment("URL"))
private val Clients = listOf(Segment("Automatic"), Segment("Manual"))

@Composable
private fun Said(theme: Theme, problem: McpProblem?, part: McpPart) {
    if (problem?.part == part && problem.variable == null) Text(problem.words, Type.labelM, theme.status.dangerText)
}

@Composable
private fun Variables(theme: Theme, form: McpForm, problem: McpProblem?) {
    SectionHeader(theme, if (form.http) "Headers" else "Environment variables", place = HeaderPlace.ListTop)
    for (v in form.variables) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val keeps = v.savedAs != null && v.value.text.isEmpty()
        val isWrong = problem?.variable == v.id
        TextField(theme, v.name, "Name", placeholder = if (form.http) "Name, such as Authorization" else "Name, such as API_KEY", error = isWrong, keyboard = Verbatim)
        TextField(theme, v.value, "Value", placeholder = if (keeps) "Saved. Type to replace it" else "Value", error = isWrong, keyboard = Verbatim, hidden = v.sensitive)
        if (isWrong) Text(problem.words, Type.labelM, theme.status.dangerText)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Secret", Type.bodyM, theme.text.primary, Modifier.weight(1f))
            // A saved secret becomes plain text only once its value is typed again.
            Toggle(theme, v.sensitive, "Secret", enabled = !keeps) { v.sensitive = it }
            IconButton(theme, Icons.Trash, if (form.http) "Remove header" else "Remove variable") { form.variables.remove(v) }
        }
    }
    Button(theme, if (form.http) "Add header" else "Add variable", Modifier.fillMaxWidth(), icon = Icons.Plus, small = true) { form.add() }
    Text("Write \${NAME} to read a value from the environment's variables instead of saving it here.", Type.labelM, theme.text.tertiary)
}

@Composable
private fun Client(theme: Theme, form: McpForm, problem: McpProblem?) {
    SectionHeader(theme, "Client registration", place = HeaderPlace.ListTop)
    Segmented(theme, Clients, if (form.manual) 1 else 0, "Client registration") { form.manual = it == 1 }
    if (form.manual) {
        TextField(theme, form.clientId, "Client ID", keyboard = Verbatim)
        TextField(theme, form.clientSecret, "Client secret", placeholder = if (form.secretSaved) "Client secret: saved" else "Client secret, only if it has one", keyboard = Verbatim, hidden = true)
        TextField(theme, form.issuer, "Issuer", keyboard = Web)
        TextField(theme, form.tokenEndpoint, "Token endpoint", keyboard = Web)
    }
    Said(theme, problem, McpPart.Client)
    Text(
        if (form.manual) "Use a client you registered with the server, for servers such as Google's that don't let T3 Code register one. Set the issuer only if it isn't the server itself, and the token endpoint only if it isn't on the issuer's address."
        else "T3 Code registers a client itself when the server signs in with OAuth and allows it.",
        Type.labelM, theme.text.tertiary,
    )
}
