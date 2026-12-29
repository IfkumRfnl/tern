// Ported from T3 Code packages/client-runtime/src/itemDetail.test.ts at 2fe9f932, MIT, see NOTICE. The duplicate-key
// check is left out: Tern's JSON does not carry it.
package dev.terncode.feature.thread

import dev.terncode.feature.thread.fake.Make
import dev.terncode.feature.thread.model.FileExcerpt
import dev.terncode.feature.thread.model.ToolDetail
import dev.terncode.feature.thread.model.contentOf
import dev.terncode.feature.thread.view.StepContent
import dev.terncode.protocol.model.DynamicToolItem
import dev.terncode.protocol.model.FileSearchItem
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ToolDetailTest {
    private fun json(text: String) = Json.parseToJsonElement(text)
    private fun tool(output: Any?, toolName: String = "screenshots", input: Any? = emptyMap<String, Any>()) =
        Make.item("dynamic_tool", "images", "toolName" to toolName, "input" to input, "output" to output) as DynamicToolItem
    private fun outputOf(output: String) = ToolDetail.outputText(tool(json(output)))

    private val path = "/repo/src/main.ts"
    private val lines = listOf("  const rows = [", "", "\t];")
    private val body = "  const rows = [\n\n\t];"

    @Test
    fun `JSON is told from text`() {
        assertTrue(ToolDetail.isJsonText("""{"screenshot":{"mimeType":"image/png"}}"""))
        assertFalse(ToolDetail.isJsonText("{\"count\":1}\n\nFinished."))
    }

    @Test
    fun `scalars stand inline and structured values as JSON`() {
        val call = ToolDetail.call(json("""{"limit":100,"includeSubagents":true,"dryRun":false,"cursor":null,"query":"100","label":"","options":{"dryRun":false},"paths":["README.md"]}"""))
        assertEquals(
            listOf(
                Triple("limit", "100", true), Triple("includeSubagents", "true", true), Triple("dryRun", "false", true), Triple("cursor", "null", true),
                Triple("query", "100", false), Triple("label", "\"\"", false), Triple("options", """{"dryRun":false}""", false), Triple("paths", """["README.md"]""", false),
            ),
            call.args!!.map { Triple(it.key, it.text, it.inlineJson) },
        )
    }

    @Test
    fun `a part of a file keeps its indentation, blank lines and offset`() {
        val outputs = listOf<Any>(
            mapOf("type" to "text", "file" to mapOf("filePath" to path, "startLine" to 21, "numLines" to 3, "content" to "  const rows = [\n\n\t];\n")),
            "   21\t  const rows = [\n   22\t\n   23\t\t];",
            listOf(mapOf("type" to "text", "text" to "Read file $path, lines 21-23\r\n21:   const rows = [\r\n22:\r\n23: \t];")),
        )
        for (output in outputs) assertEquals(FileExcerpt(path, 21, lines), FileExcerpt.of(tool(output, "Read", mapOf("file_path" to path))), output.toString())
    }

    @Test
    fun `a whole read shows without line numbers`() {
        val reads = listOf<Triple<Any, String, Any>>(
            Triple(mapOf("content" to "$body\n", "totalLines" to 4, "fileSize" to 22), "Read", mapOf("path" to path)),
            Triple(mapOf("type" to "text", "file" to mapOf("filePath" to path, "content" to body, "startLine" to 1, "numLines" to 3, "totalLines" to 3)), "Read", mapOf("path" to path)),
            Triple("1:   const rows = [\n2:\n3: \t];", "Read", mapOf("Path" to path, "path" to path)),
            Triple(body, "Read", mapOf("path" to path)),
            Triple(mapOf("message" to "<file name=\"$path\" language=\"typescript\" >\n<content>\n$body\n</content>\n</file>"), "Read", mapOf("path" to path)),
            Triple(body, "read_file", mapOf("path" to path)),
            Triple(listOf(mapOf("type" to "content", "content" to mapOf("type" to "text", "text" to "<path>$path</path>\n<content>\n1\t  const rows = [\n2\t\n3\t\t];\n</content>"))), "Read", mapOf("path" to path)),
            Triple(mapOf("content" to body), "Read", mapOf("path" to path)),
            Triple(listOf(mapOf("type" to "text", "text" to "Read file $path, lines 1-3\n1:   const rows = [\n2:\n3: \t];")), "Read", mapOf("path" to path)),
        )
        for ((output, name, input) in reads) assertEquals(FileExcerpt(path, null, lines), FileExcerpt.of(tool(output, name, input)), output.toString())
    }

    @Test
    fun `a continuation note stays apart from the lines`() {
        val note = "[Showing lines 21-23 of 100. Use offset=24 to continue.]"
        assertEquals(FileExcerpt(path, 21, lines, note), FileExcerpt.of(tool("$body\n\n$note", "read", mapOf("path" to path, "offset" to 21))))
        // OpenCode numbers the lines and has a note of its own; an end-of-file line inside the file is the file's.
        val capped = "(Output capped at 50 KB. Showing lines 21-22. Use offset=23 to continue.)"
        assertEquals(FileExcerpt(path, 21, listOf("a", "b"), capped), FileExcerpt.of(tool("21: a\n22: b\n\n$capped", "read", mapOf("filePath" to path, "offset" to 21))))
        val inside = "intro\n\n(End of file - total 50 lines)\n\nmore"
        assertEquals(FileExcerpt(path, null, inside.split("\n")), FileExcerpt.of(tool(inside, "read", mapOf("path" to path))))
        val clipped = tool("<path>$path</path>\n<content>\n21\t  const rows = [\n22\t", "Read", mapOf("path" to path, "start_line" to 21, "line_count" to 3))
        assertEquals(FileExcerpt(path, 21, lines.take(2)), FileExcerpt.of(clipped))
        assertEquals(FileExcerpt("colors.tsv", null, listOf("1\tred", "2\tblue")), FileExcerpt.of(tool("1\tred\n2\tblue\n", "Read", mapOf("path" to "colors.tsv"))))
    }

    @Test
    fun `an OpenCode read shows its lines without their numbers, and only OpenCode's`() {
        val numbered = "1:   const rows = [\n2:\n3: \t];"
        fun read(driver: String) = Make.item(
            "dynamic_tool", "read-$driver", "toolName" to "read", "input" to mapOf("filePath" to path), "output" to numbered,
            "nativeItemRef" to mapOf("driver" to driver, "nativeId" to "n", "strength" to "strong"),
        ) as DynamicToolItem
        assertEquals(FileExcerpt(path, null, lines), FileExcerpt.of(read("opencode")))
        assertEquals(FileExcerpt(path, null, numbered.split("\n")), FileExcerpt.of(read("codex")))
    }

    @Test
    fun `output that is no read stays text`() {
        for (output in listOf("Read file $path, lines 21-23\n21: first\n23: third", "Read file $path, lines 21-22\n21: first\n22: second\nOutput truncated", "The file could not be read.")) {
            assertNull(FileExcerpt.of(tool(output)), output)
        }
        assertEquals("21  first\n22  second", FileExcerpt(path, 21, listOf("first", "second")).text())
    }

    @Test
    fun `structured fields stand beside a picture's content`() {
        val image = """{"type":"image","mimeType":"image/png"}"""
        for (shape in listOf("image-only", "summary", "json")) {
            val text = when (shape) { "summary" -> """,{"type":"text","text":"Sunny"}"""; "json" -> """,{"type":"text","text":"{\"temp\":21}"}"""; else -> "" }
            val content = "[$image$text]"
            for (structured in listOf("""{"temp":21}""", """{"type":"text","text":"Sunny","temp":21}""", """{"content":[{"type":"text","text":"Sunny"}],"temp":21}""")) {
                assertEquals(ToolDetail.indented(json(structured)), outputOf("""{"structuredContent":$structured,"content":$content}"""))
                assertEquals(1, ToolDetail.imageBlocks(json(content)).size)
            }
            for (structured in listOf("null", "{}", "[]", "\"\"")) {
                val expected = when (shape) { "image-only" -> null; "summary" -> "Sunny"; else -> "{\n  \"temp\": 21\n}" }
                assertEquals(expected, outputOf("""{"structuredContent":$structured,"content":$content}"""), "$shape $structured")
                assertNull(outputOf("""{"structuredContent":$structured,"content":[{"type":"text","text":"   "}]}"""))
            }
        }
        val unrecognized = """{"structuredContent":null,"content":[{"type":"audio","data":"abc"}]}"""
        assertEquals(ToolDetail.indented(json(unrecognized)), outputOf(unrecognized))
        assertEquals("File contents", outputOf("""{"content":[{"type":"text","text":"File contents"}],"structuredContent":{"path":"read.ts","ready":true}}"""))
    }

    @Test
    fun `an MCP result's JSON shows once, and a number a double would change stays as it came`() {
        val payload = """{"projects":[{"id":"project-1","title":"Example"}],"nextCursor":20}"""
        val output = """{"content":${Json.encodeToString(kotlinx.serialization.json.JsonPrimitive.serializer(), kotlinx.serialization.json.JsonPrimitive(payload))},"_meta":{"io.modelcontextprotocol/serverInfo":{"name":"T3 Code","version":"0.1.14"}},"structuredContent":$payload}"""
        assertEquals(ToolDetail.indented(json(payload)), outputOf(output))
        val big = """{"id":1234567890123456789,"name":"x"}"""
        assertEquals(big, ToolDetail.outputText(tool(mapOf("content" to listOf(mapOf("type" to "text", "text" to big))))))
    }

    @Test
    fun `ACP content entries and an app's result show their words`() {
        assertEquals("Cloud config is up to date.\n2 profiles loaded.", outputOf("""[{"type":"content","content":{"type":"text","text":"Cloud config is up to date."}},{"type":"content","content":{"type":"text","text":"2 profiles loaded."}}]"""))
        val text = "Notice\nview\tcount\n/home\t42"
        val app = mapOf("t3McpApp" to mapOf("attachmentId" to "app-html", "server" to "repro"), "result" to mapOf("content" to listOf(mapOf("type" to "text", "text" to text))))
        assertEquals(text, ToolDetail.outputText(tool(app)))
    }

    @Test
    fun `search results stand under one heading per file`() {
        fun search(vararg results: Map<String, Any>) = Make.item("file_search", "s", "pattern" to "needle", "results" to results.toList()) as FileSearchItem
        val found = search(
            mapOf("fileName" to "src/one.ts", "line" to 2, "preview" to "  const needle = 1;"),
            mapOf("fileName" to "src/two.ts", "line" to 7, "column" to 3, "preview" to "needle()"),
            mapOf("fileName" to "src/one.ts", "line" to 9, "preview" to "return needle;"),
        )
        assertEquals("src/one.ts\n2:   const needle = 1;\n9: return needle;\n\nsrc/two.ts\n7:3: needle()", ToolDetail.searchText(found.results))
        assertEquals("a.ts\nb.ts", ToolDetail.searchText(search(mapOf("fileName" to "a.ts"), mapOf("fileName" to "b.ts")).results))
        assertEquals(StepContent.Output("pattern needle\n\na.ts"), contentOf(search(mapOf("fileName" to "a.ts")), false, "Searched"))
    }

    @Test
    fun `a tool's arguments stand above its answer`() {
        val item = tool(mapOf("content" to listOf(mapOf("type" to "text", "text" to "done"))), "deploy", mapOf("env" to "prod", "force" to true, "spec" to mapOf("a" to 1)))
        assertEquals(StepContent.Output("env prod\nforce true\nspec\n{\"a\":1}\n\ndone"), contentOf(item, false, "Deploy"))
    }
}
