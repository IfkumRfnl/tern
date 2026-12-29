// The protocol between T3 and an app of an MCP server follows packages/client-runtime/src/mcpApps/host.ts and
// packages/shared/src/mcpApp.ts of T3 Code at 58a4e59 (MIT, see NOTICE).
package dev.terncode.feature.render

import dev.terncode.calls.get
import dev.terncode.calls.items
import dev.terncode.calls.text
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** An app that a tool of an MCP server brought along. [csp] and [permissions] as the server declared them, or null. */
data class McpApp(val itemId: String, val attachmentId: String, val server: String, val tool: String, val uri: String, val csp: JsonElement?, val permissions: JsonElement?)

/** Something an app wants to save: its bytes, or the [uri] where its server has them. */
class McpFile(val name: String, val type: String, val bytes: ByteArray?, val uri: String)

/** Why the app does not get what it asked for, in words for it. */
class McpRefusal(message: String) : Exception(message)

/** What an app can ask for. Each may throw [McpRefusal]. Main thread. */
interface McpServices {
    /** Asks the user when the tool is not read-only. */
    suspend fun callTool(name: String, arguments: JsonObject): JsonElement
    suspend fun readResource(uri: String): JsonElement
    suspend fun openLink(url: String)
    suspend fun sendMessage(text: String)
    suspend fun updateContext(content: JsonArray?, structured: JsonObject?)

    /** The mode it has now. [touched]: the user has just touched the app. */
    suspend fun display(mode: String, touched: Boolean): String
    suspend fun download(files: List<McpFile>)
    fun closed()
    fun sized(height: Double)
}

/**
 * Speaks with one document of an app. What comes from the app is not trusted: it is bounded, checked, and answered in the
 * app's own terms. [context] is what the app is told of where it is; [post] hands it a message. Main thread.
 */
class McpHost(private val app: McpApp, private val version: String, private val services: McpServices, private val scope: CoroutineScope, private val context: () -> JsonObject, private val post: (JsonObject) -> Unit) {
    private var isInitialized = false
    private var isOver = false
    private var call: Pair<JsonElement?, JsonElement?>? = null
    private var isCallSent = false
    private var pending = 0
    private var told: JsonObject? = null
    private var modes: List<String>? = null
    private var next = 0
    private val asked = HashMap<String, CompletableDeferred<Unit>>()

    private fun send(message: JsonObject) {
        if (!isOver) post(message)
    }

    private fun notify(method: String, params: JsonElement) = send(buildJsonObject {
        put("jsonrpc", "2.0")
        put("method", method)
        put("params", params)
    })

    private fun respond(id: JsonPrimitive, result: JsonElement) = send(buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        put("result", result)
    })

    private fun fail(id: JsonPrimitive, code: Int, message: String) = send(buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        putJsonObject("error") {
            put("code", code)
            put("message", message)
        }
    })

    /** One message the document posted; that it is this document has been checked. */
    fun receive(raw: String, touched: Boolean) {
        if (isOver) return
        val message = runCatching { Json.parseToJsonElement(raw) }.getOrNull() as? JsonObject ?: return
        if (message.text("jsonrpc") != "2.0") return
        val id = (message["id"] as? JsonPrimitive)?.takeIf { it.isString || it.longOrNull != null || it.doubleOrNull != null }
        val method = message.text("method")
        if (raw.length > MOST || raw.toByteArray().size > MOST) {
            if (id != null && method != null) fail(id, -32600, "Message too large.")
            return
        }
        if (method == null) {
            if (id != null && ("result" in message || "error" in message)) asked.remove(id.content)?.complete(Unit)
            return
        }
        val params = message["params"] as? JsonObject ?: NONE
        if (id != null) request(id, method, params, touched) else notification(method, params)
    }

    private fun answer(id: JsonPrimitive, work: suspend () -> JsonElement) {
        if (pending >= MOST_PENDING) return fail(id, -32000, "Too many requests in flight.")
        pending++
        scope.launch {
            try {
                respond(id, work())
            } catch (e: McpRefusal) {
                fail(id, -32000, e.message ?: "Request failed.")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                fail(id, -32000, "Request failed.")
            } finally {
                pending--
            }
        }
    }

    private fun request(id: JsonPrimitive, method: String, params: JsonObject, touched: Boolean) {
        when (method) {
            "ui/initialize" -> {
                modes = (params["appCapabilities"]?.get("availableDisplayModes") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
                val now = context()
                told = now
                respond(id, buildJsonObject {
                    put("protocolVersion", PROTOCOL)
                    putJsonObject("hostInfo") {
                        put("name", "t3-code")
                        put("version", version)
                    }
                    putJsonObject("hostCapabilities") {
                        for (c in listOf("openLinks", "serverTools", "serverResources", "logging", "downloadFile")) put(c, NONE)
                        putJsonObject("message") { put("text", NONE) }
                        putJsonObject("updateModelContext") {
                            put("text", NONE)
                            put("structuredContent", NONE)
                        }
                        putJsonObject("sandbox") {
                            app.csp?.let { put("csp", it) }
                            app.permissions?.let { put("permissions", it) }
                        }
                    }
                    put("hostContext", now)
                })
            }
            "ping" -> respond(id, NONE)
            "tools/call" -> {
                val name = params.text("name")?.takeIf { it.isNotBlank() }
                val arguments = params["arguments"].let { if (it == null) NONE else it as? JsonObject }
                if (name == null || arguments == null) return fail(id, -32602, "tools/call needs a tool name and object arguments.")
                answer(id) { clean(services.callTool(name, arguments)) }
            }
            "resources/read" -> {
                val uri = params.text("uri")?.takeIf { it.isNotBlank() } ?: return fail(id, -32602, "resources/read needs a uri.")
                answer(id) { services.readResource(uri) }
            }
            "ui/open-link" -> {
                val url = params.text("url")?.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) } ?: return fail(id, -32602, "Only http(s) links can be opened.")
                answer(id) {
                    services.openLink(url)
                    NONE
                }
            }
            "ui/message" -> {
                val blocks = params["content"].let { it as? JsonArray ?: listOfNotNull(it) }
                val texts = blocks.map { b -> if (b.text("type") == "text") b.text("text") else null }
                if (params.text("role") != "user" || texts.isEmpty() || null in texts) return fail(id, -32602, "Only text messages from the user role are supported.")
                val text = texts.filterNotNull().joinToString("\n").trim()
                if (text.isEmpty()) return fail(id, -32602, "ui/message needs non-empty text.")
                answer(id) {
                    services.sendMessage(text)
                    NONE
                }
            }
            "ui/request-display-mode" -> {
                val mode = params.text("mode")
                val now = context().text("displayMode").orEmpty()
                val offered = context()["availableDisplayModes"].items.mapNotNull { (it as? JsonPrimitive)?.content }
                if (mode == null || mode == now || mode !in offered || modes.let { it != null && mode !in it }) return respond(id, modeOf(now))
                answer(id) { modeOf(services.display(mode, touched)) }
            }
            "ui/update-model-context" -> {
                val content = params["content"]
                val structured = params["structuredContent"]
                if (content != null && content !is JsonArray || structured != null && structured !is JsonObject) return fail(id, -32602, "Model context needs content blocks or an object of structured content.")
                answer(id) {
                    services.updateContext(content as? JsonArray, structured as? JsonObject)
                    NONE
                }
            }
            "ui/download-file" -> {
                val files = files(params["contents"]) ?: return fail(id, -32602, "ui/download-file needs embedded resources or resource links.")
                answer(id) {
                    try {
                        services.download(files)
                        NONE
                    } catch (_: McpRefusal) {
                        buildJsonObject { put("isError", true) }
                    }
                }
            }
            else -> fail(id, -32601, "Method not found: ${method.take(200)}")
        }
    }

    private fun modeOf(mode: String) = buildJsonObject { put("mode", mode) }

    private fun notification(method: String, params: JsonObject) {
        when (method) {
            "ui/notifications/initialized" -> if (!isInitialized) {
                isInitialized = true
                sendCall()
                changed()
            }
            "ui/notifications/size-changed" -> (params["height"] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() }?.let(services::sized)
            "ui/notifications/request-teardown" -> services.closed()
        }
    }

    /** What the tool was called with and what it gave; [result] null while it runs. */
    fun tool(arguments: JsonElement?, result: JsonElement?) {
        val known = call
        if (known == null || !isCallSent) {
            if (known?.second == null) call = arguments to result
            return sendCall()
        }
        if (known.second != null || result == null) return
        call = known.first to result
        notify("ui/notifications/tool-result", clean(result))
    }

    private fun sendCall() {
        val (arguments, result) = call ?: return
        if (!isInitialized || isCallSent) return
        isCallSent = true
        notify("ui/notifications/tool-input", buildJsonObject { put("arguments", arguments as? JsonObject ?: NONE) })
        if (result != null) notify("ui/notifications/tool-result", clean(result))
    }

    /** Where it is has changed, perhaps. */
    fun changed() {
        val before = told ?: return
        if (!isInitialized) return
        val now = context()
        told = now
        val changes = now.filter { (k, v) -> before[k] != v }
        if (changes.isNotEmpty()) notify("ui/notifications/host-context-changed", JsonObject(changes))
    }

    /** The document goes: the app may put away what it has, for two seconds. */
    suspend fun tearDown() {
        if (!isOver && isInitialized) {
            val id = "t3-host-${next++}"
            val done = CompletableDeferred<Unit>()
            asked[id] = done
            send(buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id)
                put("method", "ui/resource-teardown")
                put("params", NONE)
            })
            withTimeoutOrNull(PATIENCE) { done.await() }
            asked.remove(id)
        }
        isOver = true
    }

    fun end() {
        isOver = true
    }

    companion object {
        const val PROTOCOL = "2026-01-26"
        private const val MOST = 256 * 1024
        private const val MOST_PENDING = 16
        private const val PATIENCE = 2_000L
        private val NONE = JsonObject(emptyMap())
        private val FIELDS = mapOf("text" to listOf("text"), "image" to listOf("data", "mimeType"), "audio" to listOf("data", "mimeType"), "resource_link" to listOf("uri", "name"))

        private fun isBlock(b: JsonElement): Boolean {
            val type = b.text("type") ?: return false
            if (type == "resource") return b["resource"].let { r -> r.text("uri") != null && (r.text("text") != null || r.text("blob") != null) }
            return FIELDS[type]?.all { b.text(it) != null } == true
        }

        /** An app refuses the whole of a result for one part it does not know. */
        internal fun clean(result: JsonElement): JsonObject = buildJsonObject {
            put("content", JsonArray(result["content"].items.filter(::isBlock)))
            (result["structuredContent"] as? JsonObject)?.let { put("structuredContent", it) }
            if ((result["isError"] as? JsonPrimitive)?.content == "true") put("isError", true)
            (result["_meta"] as? JsonObject)?.let { put("_meta", it) }
        }

        /** Null when there is none. */
        fun bytes(content: JsonElement?): ByteArray? = content.text("text")?.toByteArray() ?: content.text("blob")?.let { runCatching { java.util.Base64.getDecoder().decode(it) }.getOrNull() }

        private fun nameOf(uri: String?, name: String?): String {
            val raw = name?.takeIf { it.isNotBlank() } ?: uri?.substringBefore('?')?.substringBefore('#')?.split('/')?.lastOrNull { it.isNotEmpty() } ?: "download"
            return raw.map { if (it in "\\/:*?\"<>|" || it.code < 32) '-' else it }.joinToString("").take(200).ifEmpty { "download" }
        }

        internal fun files(contents: JsonElement?): List<McpFile>? {
            val all = (contents as? JsonArray)?.takeIf { it.isNotEmpty() } ?: return null
            return all.map { e ->
                val resource = e["resource"]
                val uri = e.text("uri")
                if (e.text("type") == "resource" && resource is JsonObject) McpFile(nameOf(resource.text("uri"), resource.text("name")), resource.text("mimeType") ?: "application/octet-stream", bytes(resource) ?: return null, "")
                else if (e.text("type") == "resource_link" && uri != null) McpFile(nameOf(uri, e.text("name")), e.text("mimeType") ?: "application/octet-stream", null, uri)
                else return null
            }
        }
    }
}

internal fun JsonObjectBuilder.sides(top: Int, right: Int, bottom: Int, left: Int) = putJsonObject("safeAreaInsets") {
    put("top", top)
    put("right", right)
    put("bottom", bottom)
    put("left", left)
}
