// Ported from T3 Code apps/mobile/src/features/threads/McpSignInSheet.tsx at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.settings.tools

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.terncode.calls.Answer
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.get
import dev.terncode.calls.text
import dev.terncode.calls.texts
import dev.terncode.calls.trouble
import dev.terncode.calls.value
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.Text
import dev.terncode.design.components.TextField
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.overlay.SheetHeader
import dev.terncode.design.overlay.sheetBottom
import dev.terncode.design.page.PageWords
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Who is signed in: a server that T3 gives to agents, or an agent's own in the thread that said it needs it. */
sealed interface McpTarget {
    val server: String

    class Gateway(override val server: String, val projectId: String? = null) : McpTarget
    class OfThread(override val server: String, val threadId: String, val providerThreadId: String) : McpTarget
}

internal fun payloadOf(target: McpTarget): JsonObject = buildJsonObject {
    put("server", target.server)
    when (target) {
        is McpTarget.Gateway -> target.projectId?.let { put("projectId", it) }
        is McpTarget.OfThread -> {
            put("threadId", target.threadId)
            put("providerThreadId", target.providerThreadId)
        }
    }
}

private val McpTarget.methods: String get() = if (this is McpTarget.Gateway) "mcpGateway.signIn" else "provider.mcpSignIn"

/**
 * Signs in to an MCP server: the user approves in the browser, then pastes the address it ends at, which is often a page of
 * another machine that does not load. [done] comes when it is signed in, or was turned off instead ([McpOutcome]).
 */
fun Overlays.mcpSignIn(m: MachineCalls, target: McpTarget, onLink: (String) -> Unit, done: (McpOutcome) -> Unit) {
    openSheet("Sign in to ${target.server}") { sheet ->
        Body(theme, m, target, onLink) { outcome ->
            sheet.close()
            if (outcome != null) done(outcome)
        }
    }
}

enum class McpOutcome { SignedIn, TurnedOff, NotAgain }

@Composable
private fun Body(theme: Theme, m: MachineCalls, target: McpTarget, onLink: (String) -> Unit, over: (McpOutcome?) -> Unit) {
    val scope = rememberCoroutineScope() // closing the sheet ends it: no browser opens afterwards
    val pasted = remember { TextFieldState() } // A code: not for the saved state, which is written to the disk.
    var page by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var trouble by remember { mutableStateOf("") }
    fun run(work: suspend () -> Unit) {
        if (busy) return
        busy = true
        trouble = ""
        scope.launch {
            try {
                work()
            } finally {
                busy = false
            }
        }
    }
    fun open() = run {
        val known = page
        if (known != null) return@run onLink(known)
        val answer = m.ask("${target.methods}.start", payloadOf(target), 60_000)
        if (answer !is Answer.Given) {
            trouble = answer.trouble(m.name).orEmpty()
            return@run
        }
        val url = answer.value.text("authorizationUrl") ?: return@run over(McpOutcome.SignedIn)
        if (!url.startsWith("https://") && !url.startsWith("http://")) {
            trouble = "Could not open the sign-in page."
            return@run
        }
        page = url
        onLink(url)
    }
    fun finish() = run {
        val address = pasted.text.toString().trim()
        if (address.isEmpty()) return@run
        val answer = m.ask("${target.methods}.complete", JsonObject(payloadOf(target) + ("callbackUrl" to JsonPrimitive(address))), 60_000)
        if (answer !is Answer.Given) {
            trouble = answer.trouble(m.name).orEmpty()
            return@run
        }
        pasted.clearText()
        over(McpOutcome.SignedIn)
    }
    Column(Modifier.fillMaxWidth().sheetBottom(16.dp, keyboard = true)) {
        SheetHeader(theme, "Sign in to ${target.server}")
        Column(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(12.dp)) {
            Text("Approve access in your browser. It then opens a page that may not load: copy that page's address and paste it here.", Type.bodyM, theme.text.secondary)
            Button(theme, "Open sign-in page", Modifier.fillMaxWidth(), if (page == null) ButtonKind.Primary else ButtonKind.Secondary, Icons.Globe, enabled = !busy, onClick = ::open)
            if (page != null) {
                TextField(theme, pasted, "Address of the page your browser opened", placeholder = "http://127.0.0.1:…/callback?code=…", hidden = true, keyboard = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done), onDone = ::finish)
                Button(theme, "Finish sign-in", Modifier.fillMaxWidth(), ButtonKind.Primary, enabled = !busy && pasted.text.isNotBlank(), onClick = ::finish)
            }
            if (trouble.isNotEmpty()) PageWords(theme, trouble, bad = true)
            if (target is McpTarget.OfThread) Refuse(theme, m, target.server, !busy) { outcome, work -> run { work()?.let { trouble = it } ?: over(outcome) } }
            Button(theme, "Cancel", Modifier.fillMaxWidth()) { over(null) }
        }
    }
}

/**
 * An agent's own server can be turned off from here. One with a dot in its name cannot (Codex splits it there), and one that
 * T3 gives is switched in its settings: for those the question is not asked again.
 */
@Composable
private fun Refuse(theme: Theme, m: MachineCalls, server: String, enabled: Boolean, run: (McpOutcome, suspend () -> String?) -> Unit) {
    val config by m.config.collectAsState()
    val grants by m.grants.collectAsState()
    val settings = config["settings"] as? JsonObject ?: return
    if (!grants.grants("settings:write")) return
    val dismissed = settings.texts("dismissedMcpSignIns")
    if (!isT3Server(settings, server) && !server.contains('.')) Button(theme, "Turn off", Modifier.fillMaxWidth(), enabled = enabled) { run(McpOutcome.TurnedOff) { switchAgentServer(m, server, off = true) } }
    else if ("dismissedMcpSignIns" in settings && server !in dismissed) Button(theme, "Don't ask again", Modifier.fillMaxWidth(), enabled = enabled) {
        run(McpOutcome.NotAgain) { patch(m) { put("dismissedMcpSignIns", JsonArray((dismissed + server).map(::JsonPrimitive))) } }
    }
}
