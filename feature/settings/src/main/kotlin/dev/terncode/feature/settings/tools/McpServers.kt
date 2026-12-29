// What a machine's MCP servers are and what may be done with them. Ported from T3 Code packages/client-runtime/src/toolsSettings.ts,
// packages/shared/src/agentTools.ts and packages/contracts/src/agentTools.ts at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.settings.tools

import dev.terncode.calls.asText
import dev.terncode.calls.at
import dev.terncode.calls.fields
import dev.terncode.calls.flag
import dev.terncode.calls.get
import dev.terncode.calls.items
import dev.terncode.calls.list
import dev.terncode.calls.text
import dev.terncode.calls.texts
import dev.terncode.calls.words
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Whether the Tools page has anything to show for a machine: its gateway, its servers, or one that did not start. */
fun hasTools(config: JsonElement?): Boolean {
    val s = config["settings"]
    return s.flag("mcpGatewayEnabled") || s["mcpServers"].fields.isNotEmpty() || s.list("disabledAgentMcpServers").isNotEmpty() || failuresOf(config, null).isNotEmpty()
}

/** Whether T3 itself gives agents a server by that name, on the machine or in a project of it. */
fun isT3Server(settings: JsonElement?, name: String): Boolean = name in settings["mcpServers"].fields ||
    settings["projectSettingsOverrides"].fields.values.any { (it["mcpServers"][name] as? JsonObject)?.containsKey("transport") == true }

/** Whether T3's agents skip their own server [name]. One that T3 gives them has a switch of its own. */
internal fun isAgentServerOff(settings: JsonElement?, name: String): Boolean = name in settings.texts("disabledAgentMcpServers") && !isT3Server(settings, name)

/** A project's own servers. An entry without a transport only switches the machine's server. */
internal fun projectServers(settings: JsonElement?, projectId: String): Map<String, JsonElement> =
    settings.at("projectSettingsOverrides", projectId, "mcpServers").fields.filterValues { (it as? JsonObject)?.containsKey("transport") == true }

internal fun summaryOf(transport: JsonElement?): String = if (transport.isHttp) transport.words("url") else (listOf(transport.words("command")) + transport.texts("args")).joinToString(" ")

internal val JsonElement?.isHttp: Boolean get() = text("type") == "http"

internal enum class McpGroup(val title: String) { SignedIn("Signed in"), NeedsSignIn("Needs sign-in"), Other("Other servers") }

/** A server as the gateway sees it. */
internal class McpServer(json: JsonElement?) {
    val name = json.words("name")
    val summary = json.words("summary")
    val unavailable = json.text("unavailable")
    val signIn = json.words("signIn")
    val isUntrusted = json.text("unreachableReason") == "untrusted-certificate"

    /** The gateway being off is said once for all of them, so it does not count here. */
    val group: McpGroup get() = when {
        signIn == "signed-in" -> McpGroup.SignedIn
        signIn == "signed-out" && (unavailable == null || unavailable == "labs-off") -> McpGroup.NeedsSignIn
        else -> McpGroup.Other
    }
    val offersSignIn: Boolean get() = signIn == "signed-out" && unavailable == null
    val isUnreachable: Boolean get() = group == McpGroup.Other && signIn == "unreachable" && (unavailable == null || unavailable == "labs-off")

    private val rank: Int get() = if (signIn == "signed-in") (if (unavailable == null || unavailable == "labs-off") 0 else 1) else when (unavailable) {
        "turned-off" -> 3
        "insecure-address" -> 2
        "runs-locally" -> 1
        else -> if (signIn == "unreachable") 0 else 1
    }

    companion object {
        val ORDER: Comparator<McpServer> = compareBy<McpServer> { it.group }.thenBy { it.rank }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }
    }
}

/** What the heading alone does not say about a server. Empty: nothing. */
internal fun noteOf(server: McpServer, config: JsonElement?, ofProject: Boolean): String {
    val everyone = if (ofProject) "Every agent in this project gets it." else "Every agent gets it."
    if (server.signIn == "signed-in") return when (server.unavailable) {
        "turned-off" -> "Turned off. T3 Code still holds its sign-in."
        "runs-locally" -> "Runs on this machine. T3 Code still holds its sign-in."
        "insecure-address" -> "Plain HTTP to another machine: T3 Code won't send it a sign-in, but still holds one."
        else -> ""
    }
    if (server.group == McpGroup.NeedsSignIn) return ""
    return when (server.unavailable) {
        "turned-off" -> "Turned off in settings"
        "runs-locally" -> "Runs on this machine"
        "insecure-address" -> "Plain HTTP to another machine: T3 Code won't send it a sign-in."
        else -> when {
            server.isUntrusted && server.signIn == "unreachable" -> "Untrusted certificate. With a private CA, set NODE_EXTRA_CA_CERTS to its PEM file and restart the T3 Code server."
            server.signIn == "unreachable" -> "Unreachable: couldn't check for a sign-in"
            server.signIn == "no-sign-in" -> (if (config["transport"].list("headers").isNotEmpty()) "Uses the headers set here. " else "Needs no sign-in. ") + everyone
            else -> ""
        }
    }
}

/** What the gateway being off keeps from working. Empty: nothing. */
internal fun gatewayOffWords(enabled: Boolean, servers: List<McpServer>): String {
    if (enabled) return ""
    val off = servers.filter { it.unavailable == "labs-off" }
    val signedIn = off.any { it.signIn == "signed-in" }
    val signedOut = off.any { it.signIn == "signed-out" }
    return when {
        signedIn && signedOut -> "The MCP gateway is off. Turn it on in Labs to use sign-ins here."
        signedOut -> "The MCP gateway is off, so you can't sign in here."
        signedIn -> "The MCP gateway is off, so agents don't use these sign-ins."
        else -> ""
    }
}

/** A server that an agent could not start in a thread. */
internal class McpFailure(val provider: String, val instanceId: String, val json: JsonElement) {
    val name = json.words("name")
    val definedBy = json.words("definedBy")
    val projectId = json.text("projectId")
    val threadId = json["signIn"].text("threadId")
    val providerThreadId = json["signIn"].text("providerThreadId")
    val settingPath: String get() = when (definedBy) {
        "settings" -> "mcpServers.$name"
        "project" -> "projectSettingsOverrides.$projectId.mcpServers.$name"
        else -> "disabledAgentMcpServers"
    }
}

/** Those of the enabled agents, without the servers that were turned off since. With a project: its own and everybody's. */
internal fun failuresOf(config: JsonElement?, projectId: String?): List<McpFailure> {
    val settings = config["settings"]
    return config.list("providers").filter { it.flag("enabled") }.flatMap { p ->
        p.list("mcpStartupFailures").map { McpFailure(p.text("displayName") ?: p.words("driver"), p.words("instanceId"), it) }
    }.filter { !isAgentServerOff(settings, it.name) && (projectId == null || it.projectId == null || it.projectId == projectId) }
}

/** Where Remove takes a server from. An agent's own stays in its config: there it is turned off. */
internal sealed interface McpSource {
    data object Agent : McpSource
    class T3(val transport: JsonElement, val projectId: String? = null) : McpSource
}

/** Null when no setting can stop it. */
internal fun sourceOf(settings: JsonElement?, f: McpFailure): McpSource? = when (f.definedBy) {
    "settings" -> settings.at("mcpServers", f.name)["transport"]?.let { McpSource.T3(it) }
    "project" -> f.projectId?.let { p -> settings.at("projectSettingsOverrides", p, "mcpServers")[f.name]["transport"]?.let { McpSource.T3(it, p) } }
    else -> if (f.json.flag("canDisable") && !isT3Server(settings, f.name)) McpSource.Agent else null
}

internal fun removeWords(source: McpSource): String = when {
    source == McpSource.Agent -> "Agents in T3 Code will stop loading this server. The original config stays in place. You can turn it back on under Found in your agents."
    (source as McpSource.T3).transport.isHttp -> "T3 Code signs out unless another configuration uses this sign-in."
    else -> "Agents stop getting it from T3 Code."
}

/** A server from an agent's own config. */
internal class AgentServer(json: JsonElement?) {
    val name = json.words("name")
    val transport: JsonElement? = json["transport"]
    val isSse = json.text("unsupported") == "sse"
    val dropped = json.texts("dropped")
    val sources = json.list("sources")
    val isDisabled: Boolean get() = sources.isNotEmpty() && sources.all { it.flag("disabled") }

    /** "Claude, Codex · app": folder names, not whole paths. */
    val from: String get() = sources.map { s -> s.words("agent") + (s.text("project")?.let { " · " + it.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\') } ?: "") }.distinct().joinToString(", ")
}

private const val MOST_NAME = 48
private val NAME = Regex("[a-z][a-z0-9_-]*")
private val RESERVED = setOf("t3-code", "t3-code-direct")

internal fun isServerName(name: String) = name.length <= MOST_NAME && NAME.matches(name) && name !in RESERVED

private fun baseName(name: String) = name.lowercase().replace(Regex("[^a-z0-9_-]+"), "-").replace(Regex("^[^a-z]+"), "").trimEnd('-').take(MOST_NAME).ifEmpty { "server" }
private fun numbered(base: String, n: Int) = "${base.take(MOST_NAME - n.toString().length - 1)}-$n"

/** A name T3 takes for a server that an agent calls [name]. */
internal fun suggestName(name: String, taken: Set<String>): String {
    val base = baseName(name)
    return generateSequence(1) { it + 1 }.map { if (it == 1) base else numbered(base, it) }.first { it !in taken && it !in RESERVED }
}

private fun isSuggested(name: String, candidate: String): Boolean {
    if (candidate in RESERVED) return false
    val base = baseName(name)
    val n = Regex("-(\\d+)$").find(candidate)?.groupValues?.get(1)?.toIntOrNull()
    return candidate == base || n != null && n >= 2 && candidate == numbered(base, n)
}

private fun variablesOf(transport: JsonElement?) = if (transport.isHttp) transport.list("headers") else transport.list("env")

/** T3 has it when a server of its own by that name, or by the one an import gives, has the same address and variables. */
internal fun isInT3(server: AgentServer, servers: Map<String, JsonElement>): Boolean {
    val found = server.transport ?: return false
    return servers.any { (name, config) -> isSuggested(server.name, name) && sameAddress(found, config["transport"]) && sameVariables(found, config["transport"]) }
}

private fun sameAddress(a: JsonElement?, b: JsonElement?): Boolean = if (a.isHttp || b.isHttp) a.isHttp && b.isHttp && a.text("url") == b.text("url")
else a.text("command") == b.text("command") && a["args"].items.map { it.asText } == b["args"].items.map { it.asText }

/** One to one by name. A written value is entered again on import, so it cannot be compared. */
private fun sameVariables(found: JsonElement?, saved: JsonElement?): Boolean {
    val theirs = variablesOf(found)
    val left = variablesOf(saved).toMutableList()
    if (left.size != theirs.size) return false
    fun key(v: JsonElement) = v.words("name").let { if (found.isHttp) it.lowercase() else it }
    return theirs.sortedBy { it.flag("sensitive") }.all { v ->
        val at = left.indexOfFirst { own -> key(own) == key(v) && (v.flag("sensitive") || own.text("value") == v.text("value")) }
        if (at >= 0) left.removeAt(at)
        at >= 0
    }
}

/** What an agent's own servers are listed as: those to add first, then those T3 has, then those it cannot run. */
internal fun sortAgentServers(all: List<AgentServer>, servers: Map<String, JsonElement>): List<AgentServer> =
    all.sortedWith(compareBy<AgentServer> { if (it.transport == null) 2 else if (isInT3(it, servers)) 1 else 0 }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })

/** Whether a command server starts with every session of Claude; null where that is not a question. */
internal fun startsAlways(settings: JsonElement?, name: String, transport: JsonElement?, sources: List<JsonElement>?): Boolean? {
    if (!settings.flag("mcpGatewayEnabled") || transport == null || transport.isHttp) return null
    if (sources != null && sources.none { it.text("driver") == "claudeAgent" && it["project"] == null }) return null
    return JsonPrimitive(name) in settings["eagerMcpServers"].items
}
