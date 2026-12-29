// Ported from T3 Code packages/client-runtime/src/itemDetail.ts (`fileReadExcerpt` and its helpers) and
// packages/shared/src/toolActivity.ts (`collectToolFilePaths`) at 2fe9f932, MIT, see NOTICE.
package dev.terncode.feature.thread.model

import dev.terncode.protocol.model.DynamicToolItem
import dev.terncode.protocol.model.ItemStatus
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/** The lines of a file a tool read; [startLine] is null when it read all of it. [note] is what the tool said after. */
internal data class FileExcerpt(val path: String, val startLine: Int?, val lines: List<String>, val note: String? = null) {
    /** The lines numbered as an editor numbers them, or as they are when the read was whole. */
    fun text(): String {
        val first = startLine ?: return (lines + listOfNotNull(note)).joinToString("\n")
        val width = (first + lines.size - 1).toString().length
        return (lines.mapIndexed { i, l -> (first + i).toString().padStart(width) + "  " + l } + listOfNotNull(note)).joinToString("\n")
    }

    companion object {
        fun of(item: DynamicToolItem): FileExcerpt? {
            if (item.status != ItemStatus.Completed || item.outputOmitted) return null
            val input = item.input?.let { ToolDetail.parse(it.text) } as? JsonObject
            val output = item.output?.let { ToolDetail.parse(it.text) } ?: item.output?.let { JsonPrimitive(it.text) } ?: return null
            val openCode = item.nativeItemRef?.driver == "opencode"
            return FileReads(item.toolName.orEmpty(), input, output, openCode).excerpt()
        }

        /** `collectToolFilePaths`: the paths a call names, up to eight. */
        fun pathsOf(value: JsonElement?): List<String> = ArrayList<String>().also { collect(value, it, 0) }

        private fun collect(value: JsonElement?, paths: MutableList<String>, depth: Int) {
            if (depth > 4 || paths.size >= 8) return
            if (value is JsonArray) return value.forEach { collect(it, paths, depth + 1) }
            val o = value as? JsonObject ?: return
            for (key in PATH_KEYS) {
                val p = (o[key] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
                if (p.isBlank() || p in paths) continue
                paths += p
                if (paths.size >= 8) return
            }
            for (key in NESTED) if (key in o) collect(o[key], paths, depth + 1)
        }

        private val PATH_KEYS = listOf("path", "filePath", "file_path", "relativePath", "filename", "fileName", "newPath", "oldPath")
        private val NESTED = listOf("locations", "item", "input", "result", "rawInput", "data", "changes")
    }
}

/** The forms providers give a read in, one after another, as T3 tries them. */
private class FileReads(private val tool: String, private val input: JsonObject?, private val output: JsonElement, private val openCode: Boolean) {
    private val o = output as? JsonObject
    private val paths = FileExcerpt.pathsOf(JsonObject(mapOf("input" to (input ?: JsonObject(emptyMap())))))
    private val path = paths.singleOrNull()
    private val start = listOf("offset", "startLine", "start_line", "line").firstNotNullOfOrNull { positive(input?.get(it)) } ?: 1
    private val bounded = start > 1 || listOf("limit", "endLine", "end_line", "line_count").any { positive(input?.get(it)) != null }

    fun excerpt(): FileExcerpt? = grok() ?: claude() ?: cursor() ?: text()

    private fun grok(): FileExcerpt? {
        val file = (o?.takeIf { it.str("type") == "ReadFile" }?.get("FileContent") as? JsonObject) ?: return null
        val path = file.str("absolute_path")?.takeIf { it.isNotEmpty() } ?: return null
        val raw = file.str("raw_output") ?: return null
        val lines = split(raw) ?: return null
        val first = positive(file["offset"]) ?: start
        val returned = lines.size + if (raw.endsWith("\n")) 1 else 0
        val total = positive(file["total_lines"])
        val partial = lines.isNotEmpty() && (first > 1 || if (total == null) bounded else returned < total)
        return FileExcerpt(path, if (partial) first else null, lines)
    }

    private fun claude(): FileExcerpt? {
        val file = (o?.takeIf { it.str("type") == "text" }?.get("file") as? JsonObject) ?: return null
        val path = file.str("filePath")?.takeIf { it.isNotEmpty() } ?: return null
        val content = file.str("content") ?: return null
        val startLine = positive(file["startLine"]) ?: return null
        val lines = split(content, (file["numLines"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.toInt()) ?: return null
        val total = positive(file["totalLines"])
        val partial = lines.isNotEmpty() && (startLine > 1 || if (total != null) lines.size < total else bounded)
        return FileExcerpt(path, if (partial) startLine else null, lines)
    }

    private fun cursor(): FileExcerpt? {
        val path = path ?: return null
        val content = o?.str("content") ?: return null
        if (o["totalLines"].number() == null || o["fileSize"].number() == null) return null
        return split(content)?.let { FileExcerpt(path, null, it) }
    }

    private fun text(): FileExcerpt? {
        val raw = blocksText(output)
        val envelope = ENVELOPE.find(o?.str("message") ?: raw.orEmpty())
        if (envelope != null) return split(envelope.groupValues[2])?.let { FileExcerpt(path ?: envelope.groupValues[1], if (it.isNotEmpty() && bounded) start else null, it) }
        raw ?: return null
        HEADER.find(raw)?.let { h ->
            val first = h.groupValues[2].toInt()
            val text = split(raw.substring(h.value.length), h.groupValues[3].toInt() - first + 1)
            val lines = text?.let { numbered(it, COLON, first) } ?: return null
            return FileExcerpt(h.groupValues[1], if (lines.isNotEmpty() && (first > 1 || bounded)) first else null, lines)
        }
        PATH_HEADER.find(raw)?.let { return tagged(raw, it) }
        return plain(raw)
    }

    private fun tagged(raw: String, header: MatchResult): FileExcerpt? {
        val closed = CLOSED.find(raw)
        val body = raw.substring(header.value.length, closed?.range?.first ?: raw.length)
        val note = TAGGED_NOTE.find(body)
        val text = split(body.substring(0, note?.range?.first ?: body.length)) ?: return null
        val first = TAB.find(text.firstOrNull().orEmpty())?.groupValues?.get(1)?.toIntOrNull() ?: start
        val lines = numbered(text, TAB, first) ?: return null
        return FileExcerpt(path ?: header.groupValues[1], if (lines.isNotEmpty() && (first > 1 || closed == null || note != null)) first else null, lines, note?.groupValues?.get(1))
    }

    private fun plain(raw: String): FileExcerpt? {
        val path = path ?: return null
        val eof = EOF.find(raw)
        val continuation = CONTINUATION.find(raw)
        val note = continuation?.groupValues?.get(1) ?: eof?.groupValues?.get(2)?.trim()?.ifEmpty { null }
        val text = split(raw.substring(0, eof?.range?.first ?: continuation?.range?.first ?: raw.length)) ?: return null
        // OpenCode's `read` numbers its lines "1: text", as T3's `openCodeRead`.
        val openCodeRead = openCode && tool == "read" && input?.str("filePath") != null
        val prefix = when {
            eof != null || !continuation?.groupValues?.get(3).isNullOrEmpty() || openCodeRead || listOf("Path", "AbsolutePath", "absolute_path").any { input?.str(it) != null } -> COLON
            tool == "Read" && input?.str("file_path") != null -> TAB
            else -> null
        }
        val first = prefix?.find(text.firstOrNull().orEmpty())?.groupValues?.get(1)?.toIntOrNull()
            ?: continuation?.groupValues?.get(2)?.takeIf { it.isNotEmpty() }?.toIntOrNull() ?: start
        val lines = prefix?.let { numbered(text, it, first) } ?: text
        val partial = lines.isNotEmpty() && (first > 1 || continuation != null || if (eof != null) lines.size < eof.groupValues[1].toInt() else bounded)
        return FileExcerpt(path, if (partial) first else null, lines, note)
    }

    /** `splitFileReadLines`: null when there are too many, or not the number the tool said. */
    private fun split(text: String, expected: Int? = null): List<String>? {
        val lines = text.split(NEWLINE, MOST + 2).toMutableList()
        if (lines.last() == "" && lines.size != expected) lines.removeAt(lines.size - 1)
        if (lines.size > MOST || (expected != null && lines.size != expected)) return null
        return lines
    }

    /** `numberedFileReadLines`: the lines without their numbers, when they count up from [first]. */
    private fun numbered(lines: List<String>, prefix: Regex, first: Int): List<String>? {
        if (first < 1) return null
        return lines.mapIndexed { i, line ->
            val m = prefix.matchEntire(line) ?: return null
            if (m.groupValues[1].toLongOrNull() != (first + i).toLong()) return null
            m.groupValues[2]
        }
    }

    private fun blocksText(e: JsonElement): String? = ToolDetail.blocksText(e)

    private fun positive(e: JsonElement?): Int? = e.number()?.takeIf { it in 1..Int.MAX_VALUE.toLong() }?.toInt()

    private fun JsonElement?.number(): Long? = (this as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private companion object {
        const val MOST = 2000
        const val REMINDER = "<system-reminder>[\\s\\S]*</system-reminder>"
        val NEWLINE = Regex("\\r?\\n")
        val COLON = Regex("^ *(\\d+): ?(.*)$", RegexOption.DOT_MATCHES_ALL)
        val TAB = Regex("^ *(\\d+) *\\t(.*)$", RegexOption.DOT_MATCHES_ALL)
        val ENVELOPE = Regex("^<file name=\"([^\"\\r\\n]+)\"(?: language=\"[^\"\\r\\n]+\")?[ \\t]*>\\r?\\n<content>\\r?\\n([\\s\\S]*)\\r?\\n</content>\\r?\\n</file>\\r?\\n?$")
        val HEADER = Regex("^Read file (.+), lines (\\d+)-(\\d+)\\r?\\n")
        val PATH_HEADER = Regex("^<path>([^\\r\\n]+)</path>\\r?\\n<content>\\r?\\n")
        val CLOSED = Regex("(?:\\r?\\n)?</content>(?:\\r?\\n)?$")
        val TAGGED_NOTE = Regex("(?:^|\\r?\\n)(\\.\\.\\. \\[showing [^\\r\\n]+])\\r?\\n?$")
        val EOF = Regex("\\r?\\n\\r?\\n\\(End of file - total (\\d+) lines\\)(?:\\r?\\n\\r?\\n($REMINDER))?\\r?\\n?$")
        val CONTINUATION = Regex("\\r?\\n\\r?\\n(\\[(?:Showing lines (\\d+)-\\d+ of \\d+(?: \\([^)\\r\\n]*\\))?\\.|\\d+ more lines in file\\.) Use offset=\\d+ to continue\\.]|" +
            "\\((?:Output capped at [^)\\r\\n]+\\. )?Showing lines (\\d+)-\\d+(?: of \\d+)?\\. Use offset=\\d+ to continue\\.\\)(?:\\r?\\n\\r?\\n$REMINDER)?)\\r?\\n?$")
    }
}
