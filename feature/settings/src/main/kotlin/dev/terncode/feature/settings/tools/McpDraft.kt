// A server while it is written down. Ported from T3 Code packages/client-runtime/src/mcpServerForm.ts at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.settings.tools

import dev.terncode.calls.flag
import dev.terncode.calls.get
import dev.terncode.calls.list
import dev.terncode.calls.text
import dev.terncode.calls.texts
import dev.terncode.calls.words
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** An environment variable or a header. [savedAs]: the name its secret is kept under on the machine, which never sends it. */
internal data class McpVariable(val id: Int, val name: String, val value: String, val sensitive: Boolean, val savedAs: String? = null) {
    val keepsSaved: Boolean get() = savedAs != null && value.isEmpty()
    val isBlank: Boolean get() = savedAs == null && name.isBlank() && value.isEmpty()
}

internal data class McpDraft(
    val name: String = "", val http: Boolean = false, val command: String = "",
    /** One a line, so that one can hold spaces. */
    val args: String = "",
    /** As saved: given back exactly while [args] is as it was. */
    val savedArgs: List<String>? = null,
    val url: String = "", val variables: List<McpVariable> = emptyList(),
    /** The user's own client. Off, T3 registers one. */
    val manual: Boolean = false, val clientId: String = "", val clientSecret: String = "", val secretSaved: Boolean = false, val issuer: String = "", val tokenEndpoint: String = "",
)

internal fun draftOf(name: String, transport: JsonElement?): McpDraft {
    val http = transport.isHttp
    val oauth = transport["oauth"]
    val secret = oauth["clientSecret"]
    return McpDraft(
        name, http, transport.text("command").orEmpty(), transport.texts("args").joinToString("\n"), if (transport == null || http) null else transport.texts("args"), transport.text("url").orEmpty(),
        transport.list(if (http) "headers" else "env").mapIndexed { i, v -> McpVariable(i, v.words("name"), v.words("value"), v.flag("sensitive"), if (v.flag("valueRedacted")) v.words("name") else null) },
        oauth is JsonObject, oauth.text("clientId").orEmpty(), if (secret.flag("valueRedacted")) "" else secret.text("value").orEmpty(), secret.flag("valueRedacted"), oauth.text("issuer").orEmpty(), oauth.text("tokenEndpoint").orEmpty(),
    )
}

internal enum class McpPart { Server, Variables, Client }

/** The first thing that keeps a draft from being saved. */
internal data class McpProblem(val part: McpPart, val words: String, val variable: Int? = null)

private val VARIABLE = Regex("[^\\s=:]+")
private val REFERENCE = Regex("\\$\\{(?:env:)?[A-Za-z_][A-Za-z0-9_]*(?::-[^}]*)?\\}")
private val WEB = Regex("https?://(?:[^\\s/?#@]*@)?(?:\\[[0-9a-f:.]+]|[^\\s/?#:@]+)(?::\\d{0,5})?(?:[/?#].*)?", RegexOption.IGNORE_CASE)
private const val NOT_WEB = "Enter an http:// or https:// URL."

/** Whether it is an address once the machine has filled in its `${NAME}`s. One at the start can hold the scheme. */
private fun isAddress(url: String): Boolean {
    if (REFERENCE.find(url)?.range?.first == 0) return true
    return WEB.matches(REFERENCE.replace(url) { if (Regex(":\\d*$").containsMatchIn(url.substring(0, it.range.first))) "0" else "x" })
}

/** [taken]: the names of the other servers. */
internal fun problemOf(d: McpDraft, taken: Set<String>): McpProblem? {
    val name = d.name.trim()
    if (!isServerName(name)) return McpProblem(McpPart.Server, "Use lowercase letters, digits, - and _, starting with a letter.")
    if (name in taken) return McpProblem(McpPart.Server, "T3 Code already has a server with this name.")
    if (!d.http && d.command.isBlank()) return McpProblem(McpPart.Server, "Enter the command that starts the server.")
    if (d.http) {
        if (d.url.isBlank()) return McpProblem(McpPart.Server, "Enter the server's URL.")
        if (!isAddress(d.url.trim())) return McpProblem(McpPart.Server, NOT_WEB)
        if (d.manual && d.clientId.isBlank()) return McpProblem(McpPart.Client, "Enter the client ID you registered.")
        if (d.manual && listOf(d.issuer, d.tokenEndpoint).any { it.isNotBlank() && !WEB.matches(it.trim()) }) return McpProblem(McpPart.Client, NOT_WEB)
    }
    val seen = HashSet<String>()
    for (v in d.variables) {
        val n = v.name.trim()
        if (!VARIABLE.matches(n)) return McpProblem(McpPart.Variables, "Give it a name without spaces.", v.id)
        if (!seen.add(if (d.http) n.lowercase() else n)) return McpProblem(McpPart.Variables, "This name is already used above.", v.id)
        if (v.value.isEmpty() && v.sensitive && !v.keepsSaved) return McpProblem(McpPart.Variables, "Enter a value, or remove it.", v.id)
    }
    return null
}

private fun variableJson(server: String, v: McpVariable) = buildJsonObject {
    val name = v.name.trim()
    put("name", name)
    put("value", v.value)
    put("sensitive", v.keepsSaved || v.sensitive)
    if (v.keepsSaved) {
        put("valueRedacted", true)
        // Renamed: the machine is told where the secret was, so that it moves with it.
        if (v.savedAs != name) putJsonObject("storedAs") {
            put("server", server)
            put("variable", v.savedAs)
        }
    }
}

/** What is saved. [enabled]: of the server that is edited or taken over. */
internal fun configOf(d: McpDraft, enabled: Boolean = true): JsonObject = buildJsonObject {
    val variables = buildJsonArray { d.variables.forEach { add(variableJson(d.name.trim(), it)) } }
    put("enabled", enabled)
    putJsonObject("transport") {
        put("type", if (d.http) "http" else "stdio")
        if (d.http) {
            put("url", d.url.trim())
            put("headers", variables)
            if (d.manual && d.clientId.isNotBlank()) putJsonObject("oauth") { client(d) }
        } else {
            put("command", d.command.trim())
            // A line can hold neither an empty argument nor a line break, so untouched ones stay as they were.
            val args = d.savedArgs?.takeIf { it.joinToString("\n") == d.args } ?: d.args.split("\n").filter { it.isNotBlank() }
            put("args", buildJsonArray { args.forEach { add(JsonPrimitive(it)) } })
            put("env", variables)
        }
    }
}

private fun JsonObjectBuilder.client(d: McpDraft) {
    put("clientId", d.clientId.trim())
    if (d.issuer.isNotBlank()) put("issuer", d.issuer.trim())
    if (d.tokenEndpoint.isNotBlank()) put("tokenEndpoint", d.tokenEndpoint.trim())
    if (d.clientSecret.isNotEmpty() || d.secretSaved) putJsonObject("clientSecret") {
        put("value", d.clientSecret)
        put("sensitive", true)
        if (d.clientSecret.isEmpty()) put("valueRedacted", true)
    }
}
