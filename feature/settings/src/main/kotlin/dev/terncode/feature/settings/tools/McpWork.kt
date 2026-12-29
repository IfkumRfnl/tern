// What is asked of a machine about its MCP servers. Ported from T3 Code packages/client-runtime/src/{toolsSettings.ts,mcpServerForm.ts}
// and state/server.ts (writeAgentMcpServerOff) at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.settings.tools

import dev.terncode.calls.MachineCalls
import dev.terncode.calls.at
import dev.terncode.calls.fields
import dev.terncode.calls.flag
import dev.terncode.calls.get
import dev.terncode.calls.text
import dev.terncode.calls.texts
import dev.terncode.calls.trouble
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** Each answers with what went wrong, or null. Main thread. */
internal suspend fun patch(m: MachineCalls, body: JsonObjectBuilder.() -> Unit): String? = m.ask("server.updateSettings", buildJsonObject { putJsonObject("patch", body) }).trouble(m.name)

internal suspend fun signOut(m: MachineCalls, server: String, projectId: String? = null): String? = m.ask("mcpGateway.signOut", buildJsonObject {
    put("server", server)
    projectId?.let { put("projectId", it) }
}, 60_000).trouble(m.name)

/** Signs out of a server at an address, then removes it. When the sign-out fails, the server stays. */
internal suspend fun removeServer(m: MachineCalls, name: String, source: McpSource): String? {
    if (source !is McpSource.T3) return switchAgentServer(m, name, off = true)
    if (source.transport.isHttp) m.ask("mcpGateway.signOut", buildJsonObject {
        put("server", name)
        put("removingFrom", source.projectId?.let(::JsonPrimitive) ?: JsonNull)
    }, 60_000).trouble(m.name)?.let { return it }
    return patch(m) {
        if (source.projectId == null) putJsonObject("mcpServers") { put(name, JsonNull) } else putJsonObject("removeProjectMcpServer") {
            put("projectId", source.projectId)
            put("name", name)
        }
    }
}

/** The list as this phone wrote it last, until the machine has answered: lists are replaced whole and the settings come later. */
private val writing = HashMap<String, List<String>>()

/** Turns an agent's own server off, or on again, for the agents in T3 Code. Its config stays as it is. */
suspend fun switchAgentServer(m: MachineCalls, name: String, off: Boolean): String? {
    val config: JsonElement = m.config.value
    if (config.at("environment", "capabilities").flag("agentMcpServerUpdates")) return patch(m) {
        putJsonObject("setAgentMcpServerOff") {
            put("name", name)
            put("off", off)
        }
    }
    val others = (writing[m.environmentId] ?: config["settings"].texts("disabledAgentMcpServers")) - name
    val next = if (off) others + name else others
    writing[m.environmentId] = next
    try {
        return patch(m) { put("disabledAgentMcpServers", buildJsonArray { next.forEach { add(JsonPrimitive(it)) } }) }
    } finally {
        if (writing[m.environmentId] === next) writing -= m.environmentId
    }
}

/** What the form is open for. [saved]: the server's config as it was. */
internal sealed interface McpMode {
    data object Add : McpMode
    class Edit(val name: String, val saved: JsonElement) : McpMode
    class Import(val name: String, val server: AgentServer) : McpMode
}

internal sealed interface McpSaved {
    class Done(val name: String, val config: JsonObject) : McpSaved
    class Failed(val words: String) : McpSaved

    /** Somebody removed it meanwhile: saving would bring it back. */
    data object Gone : McpSaved
}

/**
 * Saves a draft that has no problem. T3's sign-in belongs to the address of a server: at a new one the old grant would be
 * out of reach, so it goes first.
 */
internal suspend fun saveServer(m: MachineCalls, mode: McpMode, draft: McpDraft): McpSaved {
    val name = draft.name.trim()
    val config = configOf(draft, when (mode) {
        McpMode.Add -> true
        is McpMode.Edit -> (mode.saved["enabled"] as? JsonPrimitive)?.content != "false"
        is McpMode.Import -> !mode.server.isDisabled
    })
    val before = (mode as? McpMode.Edit)?.saved?.get("transport")
    fun isThere() = name in m.config.value["settings"]["mcpServers"].fields
    if (mode is McpMode.Edit && !isThere()) return McpSaved.Gone
    if (before.isHttp && before.text("url") != config["transport"].text("url")) {
        signOut(m, name)?.let { return McpSaved.Failed(it) }
        if (!isThere()) return McpSaved.Gone
    }
    return patch(m) { putJsonObject("mcpServers") { put(name, config) } }?.let { McpSaved.Failed(it) } ?: McpSaved.Done(name, config)
}
