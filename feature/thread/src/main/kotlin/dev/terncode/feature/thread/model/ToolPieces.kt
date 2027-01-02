package dev.terncode.feature.thread.model

import dev.terncode.protocol.model.DynamicToolItem
import dev.terncode.protocol.model.ItemStatus
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.doubleOrNull

/** The tools of T3's own that show the user something, in place of a step. */
internal fun toolPiece(item: DynamicToolItem): Piece? {
    val tool = item.toolName ?: return null
    item.output?.takeIf { it.text.length <= MOST_APP && APP in it.text }?.let { raw ->
        val o = runCatching { raw.parse() }.getOrNull() as? JsonObject
        (o?.get(APP) as? JsonObject)?.let { appOf(item.id, tool, it) }?.let { return Piece.Shown(item.id, item.runId, it) }
    }
    if (item.status != ItemStatus.Completed) return null
    if (!tool.endsWith("html_render") && !tool.endsWith("send_to_user") && !tool.endsWith("message_user") && !tool.endsWith(SETS_WIDGET) && tool != "execute") return null
    val raw = item.output?.takeIf { it.text.length <= MOST } ?: return null
    val data = try {
        resultOf(raw.parse(), 0)
    } catch (_: IllegalArgumentException) {
        null
    } ?: return null
    (data["sentMessage"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() && it.length <= MOST_SENT }?.let { return Piece.Sent(item.id, item.runId, it) }
    homeWidgetOf(tool, data)?.let { return Piece.Shown(item.id, item.runId, it) }
    return (data["htmlRender"] as? JsonObject)?.let { pageOf(it) }?.let { Piece.Shown(item.id, item.runId, it) }
}

/** What a tool answered, out of whatever it is wrapped in; null when it failed. */
private fun resultOf(e: JsonElement, depth: Int): JsonObject? = when {
    depth > DEPTH -> null
    e is JsonPrimitive && e.isString -> runCatching { resultOf(Json.parseToJsonElement(e.content), depth + 1) }.getOrNull()
    e is JsonArray -> e.take(BLOCKS).firstNotNullOfOrNull { b -> (b as? JsonObject)?.get("text")?.let { resultOf(it, depth + 1) } }
    e is JsonObject -> {
        val failed = (e["isError"] as? JsonPrimitive)?.contentOrNull == "true" || (e["is_error"] as? JsonPrimitive)?.contentOrNull == "true"
        val inner = e["structuredContent"] ?: e["content"]
        if (failed) null else if (inner != null && inner !is JsonPrimitive) resultOf(inner, depth + 1) else e
    }
    else -> null
}

/** Only of the server and the tool that the call went to: a tool cannot pass for another's app. */
private fun appOf(itemId: String, tool: String, o: JsonObject): PageRef? {
    fun word(key: String, most: Int = 256) = (o[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() && it.length <= most }
    val attachment = word("attachmentId") ?: return null
    val server = word("server") ?: return null
    val name = word("tool") ?: return null
    val uri = word("resourceUri", 4096)?.takeIf { it.startsWith("ui://") } ?: return null
    if (tool != "$server.$name" && tool != claudeName(server, name)) return null
    return PageRef(attachment, server, 420, emptyList(), AppRef(itemId, server, name, uri, (o["csp"] as? JsonObject)?.toString().orEmpty(), (o["permissions"] as? JsonObject)?.toString().orEmpty()))
}

private fun claudeName(server: String, tool: String): String {
    fun part(s: String) = s.replace(Regex("[^a-zA-Z0-9_-]"), "_")
    val s = part(server).let { if (server.startsWith("claude.ai ")) it.replace(Regex("_+"), "_").trim('_') else it }
    return "mcp__${s}__${part(tool)}"
}

private fun pageOf(o: JsonObject): PageRef? {
    val id = (o["attachmentId"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotEmpty() && it.length <= 256 } ?: return null
    val height = (o["height"] as? JsonPrimitive)?.doubleOrNull ?: return null
    val title = (o["title"] as? JsonPrimitive)?.contentOrNull?.trim()?.take(200).orEmpty().ifEmpty { "Page" }
    val heights = (o["heights"] as? JsonArray).orEmpty().take(24).mapNotNull { p ->
        val pair = p as? JsonArray ?: return@mapNotNull null
        val w = (pair.getOrNull(0) as? JsonPrimitive)?.intOrNull ?: return@mapNotNull null
        val h = (pair.getOrNull(1) as? JsonPrimitive)?.doubleOrNull ?: return@mapNotNull null
        w to h.toInt().coerceIn(PageRef.LEAST, PageRef.MOST)
    }.sortedBy { it.first }
    return PageRef(id, title, height.toInt().coerceIn(PageRef.LEAST, PageRef.MOST), heights)
}

private const val MOST = 65_536
private const val MOST_APP = 1 shl 20
private const val APP = "t3McpApp"
private const val MOST_SENT = 20_000
private const val DEPTH = 8
private const val BLOCKS = 32
