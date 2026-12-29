// Ported from T3 Code packages/client-runtime/src/itemDetail.ts (`toolCallLines`, `textFromBlocks`, `formatToolValue`,
// `prettyJsonText`, `isJsonToolText`, `turnItemOutputText`, `groupFileSearchResults`, `fileSearchFailureText`) and
// packages/shared/src/toolOutput.ts (`readToolOutputImage`, `toolOutputImageBlocks`, `mcpToolResultOutput`) at 2fe9f932,
// MIT, see NOTICE. JSON here keeps keys in their order and numbers as they were written, so only a number a double
// would change makes text stay as it came, as T3's `hasLossyJson` does.
package dev.terncode.feature.thread.model

import dev.terncode.protocol.model.DynamicToolItem
import dev.terncode.protocol.model.FileSearchItem
import dev.terncode.protocol.model.FileSearchResult
import dev.terncode.protocol.model.ItemStatus
import dev.terncode.protocol.model.ViewedImages
import dev.terncode.protocol.model.WebSearchResult
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.math.BigDecimal

/** What is behind a tool's row, in words: its arguments, what it answered, what it found. */
internal object ToolDetail {
    /** One argument: [inlineJson] for a number, a truth or null, which stand as they are. */
    class Argument(val key: String, val text: String, val inlineJson: Boolean)

    /** `toolCallLines` of a tool's input: its arguments one by one, or, of anything but an object, its text. */
    class Call(val args: List<Argument>?, val argsText: String?) {
        val isEmpty: Boolean get() = args == null && argsText == null
    }

    fun call(args: JsonElement?): Call {
        if (args is JsonObject && !isSummarized(args)) {
            val entries = args.map { (key, value) ->
                val text = if (value is JsonPrimitive && value.isString && value.content.isNotEmpty()) value.content else compact(value)
                Argument(key, text, value is JsonNull || (value is JsonPrimitive && !value.isString) || key == "include" && value is JsonArray && value.all { it is JsonPrimitive && it.isString })
            }
            return Call(entries.ifEmpty { null }, null)
        }
        return Call(null, valueText(args))
    }

    /** `turnItemOutputText` of a tool: an app's call shows the result it wraps, a picture's read only its words. */
    fun outputText(item: DynamicToolItem): String? {
        if (item.outputOmitted) return null
        val output = item.output?.let { raw -> if (raw.text.length > LONGEST) return raw.text else parse(raw.text) ?: return raw.text }
        if (output !is JsonObject || APP_KEY !in output || "result" !in output) return valueText(output, ViewedImages.of(item) != null)
        val result = output["result"]
        return valueText(if (result is JsonObject) mcpResult(result) else result, false, emptyList())
    }

    /** `formatToolValue`. */
    fun valueText(value: JsonElement?, imagePreview: Boolean = false, previewed: List<JsonElement> = imageBlocks(value)): String? {
        if (value == null || value is JsonNull) return null
        if (imagePreview && value is JsonObject) {
            if (value.str("type") == "image") return null
            if ((value["structuredContent"] as? JsonObject)?.str("type") == "image") return valueText(value["content"], true, previewed)
        }
        val text = textOf(value, 0, previewed)
        if (text != null) return if (text.isNotBlank()) pretty(text) else null
        return jsonText(value)
    }

    fun blocksText(value: JsonElement?): String? = textOf(value, 0, emptyList())

    /** `textFromBlocks`: the words of MCP and ACP content blocks; null where the value is something else. */
    private fun textOf(value: JsonElement?, depth: Int, previewed: List<JsonElement>): String? {
        if (depth > DEPTH || value == null) return null
        if (value is JsonPrimitive) return if (value.isString) value.content else null
        if (value is JsonArray) {
            val parts = value.map { textOf(it, depth + 1, previewed) ?: return null }
            return parts.filter { it.isNotEmpty() }.joinToString("\n")
        }
        val o = value as? JsonObject ?: return null
        when (o.str("type")) {
            "text" -> o.str("text")?.let { return it }
            "content" -> (o["content"] as? JsonObject)?.let { return textOf(it, depth + 1, previewed) }
            "image" -> return if (previewed.any { it === o }) "" else "[image]"
            "resource_link" -> o.str("uri")?.let { return it }
            "resource" -> (o["resource"] as? JsonObject)?.let { r -> (r.str("text") ?: r.str("uri"))?.let { return it } }
        }
        val keys = o.keys.filter { it != "isError" && it != "is_error" && it != "_meta" }
        if (keys == listOf("content")) return textOf(o["content"], depth + 1, previewed)
        if (keys.size == 2 && "content" in keys && "structuredContent" in keys) return withStructured(o, depth, previewed)
        return null
    }

    private fun withStructured(o: JsonObject, depth: Int, previewed: List<JsonElement>): String? {
        val text = textOf(o["content"], depth + 1, previewed)
        val images = (o["content"] as? JsonArray)?.filter { (it as? JsonObject)?.str("type") == "image" }.orEmpty()
        val structured = jsonText(o["structuredContent"])
        if (structured != null && (images.isNotEmpty() || text.isNullOrBlank())) {
            val markers = textOf(JsonArray(images), depth + 1, previewed)
            return listOfNotNull(structured, markers).filter { it.isNotEmpty() }.joinToString("\n")
        }
        return text
    }

    /** `isJsonToolText`: one JSON document, several apart, or one per line. */
    fun isJsonText(text: String): Boolean {
        if (parse(text) != null) return true
        val trimmed = text.trim()
        val documents = trimmed.split(DOCUMENTS)
        if (documents.size > 1 && documents.all { parse(it) != null }) return true
        return trimmed.split(LINES).all { it.firstOrNull().let { c -> c == '[' || c == '{' } && parse(it) != null }
    }

    /** `prettyJsonText`: JSON indented as T3 indents it; anything else, or JSON a reader would change, as it came. */
    fun pretty(text: String): String {
        val trimmed = text.trim()
        if (!trimmed.startsWith('[') && !trimmed.startsWith('{')) return text
        parse(trimmed)?.let { return if (isLossy(it)) text else indented(it) }
        val documents = trimmed.split('\n').filter { it.isNotBlank() }.map { parse(it.trim()) ?: return text }
        if (documents.any(::isLossy)) return text
        return documents.joinToString("\n\n", transform = ::indented)
    }

    /** `formatJsonValue`. */
    private fun jsonText(value: JsonElement?): String? {
        if (value == null || value is JsonNull) return null
        if (value is JsonPrimitive && value.isString && value.content.isBlank()) return null
        val json = indented(value)
        return if (json == "{}" || json == "[]") null else json
    }

    /** `fileSearchResultsText`: under one heading per file, in the order seen, as `rg --heading` prints them. */
    fun searchText(results: List<FileSearchResult>): String? {
        if (results.isEmpty()) return null
        val groups = results.groupBy { it.fileName }.map { (file, found) ->
            listOf(file) + found.mapNotNull { r ->
                val preview = r.preview?.trimEnd().orEmpty()
                val line = r.line ?: return@mapNotNull preview.takeIf { it.isNotBlank() }
                "$line${r.column?.let { ":$it" } ?: ""}: $preview".trimEnd()
            }
        }
        return if (groups.all { it.size == 1 }) groups.joinToString("\n") { it[0] } else groups.joinToString("\n\n") { it.joinToString("\n") }
    }

    /** `fileSearchFailureText`: a failed search keeps its error as the one preview under its root. */
    fun searchFailure(item: FileSearchItem): String? {
        if (item.status != ItemStatus.Failed || item.results.size != 1) return null
        val r = item.results[0]
        if (r.line != null || r.column != null) return null
        val preview = r.preview?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val error = if (preview.startsWith("{")) parse(preview) as? JsonObject else null
        val message = error?.takeIf { it.size == 1 }?.str("message")?.trim()?.takeIf { it.isNotEmpty() }
        return message ?: preview
    }

    /** A web search's results: title, address, snippet. */
    fun webText(results: List<WebSearchResult>): String? = if (results.isEmpty()) null else results.joinToString("\n\n") { r ->
        listOfNotNull(r.title?.trim()?.ifEmpty { null } ?: r.url, if (r.title != null) r.url else null, r.snippet?.trim()?.ifEmpty { null })
            .filter { it.isNotEmpty() }.joinToString("\n")
    }

    /** `toolOutputImageBlocks`: the pictures a tool answered with, up to eight. */
    fun imageBlocks(value: JsonElement?): List<JsonElement> {
        val blocks = when (value) {
            is JsonArray -> value
            is JsonObject -> value["content"] as? JsonArray ?: listOf(value)
            null -> emptyList()
            else -> listOf(value)
        }
        return blocks.filter(::isImage).take(MOST_IMAGES)
    }

    /** `readToolOutputImage`: a picture of a kind a provider takes, inline or by its base64 source. */
    private fun isImage(block: JsonElement): Boolean {
        val o = block as? JsonObject ?: return false
        if (o.str("type") != "image") return false
        val source = o["source"] as? JsonObject
        if (source != null && source.str("type") != "base64") return false
        val mime = (if (source == null) o.str("mimeType") else source.str("media_type")) ?: return false
        return mime.lowercase() in IMAGE_TYPES
    }

    private fun mcpResult(result: JsonObject): JsonElement? {
        val structured = result["structuredContent"]?.takeUnless { (it is JsonObject && it.isEmpty()) || (it is JsonArray && it.isEmpty()) || it is JsonNull }
        if (structured != null && imageBlocks(result["content"]).isNotEmpty()) return JsonObject(mapOf("content" to (result["content"] ?: JsonNull), "structuredContent" to structured))
        return structured ?: result["content"]
    }

    private fun isSummarized(o: JsonObject) = (o["truncated"] as? JsonPrimitive)?.content == "true" && (o["summary"] as? JsonPrimitive)?.isString == true

    /** A number a double would change, or minus zero: JSON.parse would not keep it. */
    private fun isLossy(e: JsonElement): Boolean = when (e) {
        is JsonObject -> e.values.any(::isLossy)
        is JsonArray -> e.any(::isLossy)
        is JsonPrimitive -> !e.isString && e !is JsonNull && e.content != "true" && e.content != "false" && changes(e.content)
    }

    private fun changes(number: String): Boolean {
        val exact = runCatching { BigDecimal(number) }.getOrNull() ?: return false
        val double = number.toDoubleOrNull() ?: return true
        if (double.isInfinite() || (double == 0.0 && 1.0 / double < 0)) return true
        val integer = '.' !in number && 'e' !in number && 'E' !in number
        if (integer && exact.abs() > SAFE) return true
        return exact.compareTo(BigDecimal(double.toString())) != 0
    }

    /** JSON as JSON.parse takes it: kotlinx would also take a bare word as a value. */
    fun parse(text: String): JsonElement? = runCatching { Json.parseToJsonElement(text) }.getOrNull()?.takeIf(::isStrict)

    private fun isStrict(e: JsonElement): Boolean = when (e) {
        is JsonObject -> e.values.all(::isStrict)
        is JsonArray -> e.all(::isStrict)
        is JsonPrimitive -> e.isString || e is JsonNull || e.content == "true" || e.content == "false" || NUMBER.matches(e.content)
    }

    fun compact(e: JsonElement): String = Json.encodeToString(JsonElement.serializer(), e)

    fun indented(e: JsonElement): String = PRETTY.encodeToString(JsonElement.serializer(), e)

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    @OptIn(ExperimentalSerializationApi::class)
    private val PRETTY = Json { prettyPrint = true; prettyPrintIndent = "  " }
    private val SAFE = BigDecimal(9007199254740991L)
    private val NUMBER = Regex("""-?(?:0|[1-9]\d*)(?:\.\d+)?(?:[eE][+-]?\d+)?""")
    private val DOCUMENTS = Regex("\\n\\s*\\n")
    private val LINES = Regex("\\n\\s*")
    private val IMAGE_TYPES = setOf("image/png", "image/jpeg", "image/gif", "image/webp")
    private const val APP_KEY = "t3McpApp"
    private const val DEPTH = 4
    private const val MOST_IMAGES = 8
    private const val LONGEST = 1 shl 20
}
