package dev.terncode.feature.thread

import dev.terncode.feature.thread.model.PageRef
import dev.terncode.feature.thread.model.Piece
import dev.terncode.feature.thread.model.toolPiece
import dev.terncode.protocol.model.DynamicToolItem
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ToolPiecesTest {
    private fun item(tool: String, output: String, status: String = "completed"): DynamicToolItem = Json { ignoreUnknownKeys = true }.decodeFromString(
        DynamicToolItem.serializer(),
        """{"id":"i","threadId":"t","type":"dynamic_tool","status":"$status","toolName":"$tool","output":$output,"ordinal":1,"updatedAt":"2026-12-01T00:00:00Z"}""",
    )

    private val page = """{"htmlRender":{"attachmentId":"a1","title":" Chart ","height":300.4,"heights":[[728,300],[320,460],[430,400]]}}"""

    @Test
    fun `a page in whatever it is wrapped`() {
        val wrapped = listOf(page, """{"structuredContent":$page}""", """{"content":[{"type":"text","text":${JsonPrimitive(page)}}]}""", JsonPrimitive(page).toString())
        for (w in wrapped) {
            val p = (toolPiece(item("mcp__t3-code__html_render", w)) as Piece.Shown).page
            assertEquals(PageRef("a1", "Chart", 300, listOf(320 to 460, 430 to 400, 728 to 300)), p)
        }
        assertNull(toolPiece(item("mcp__t3-code__html_render", """{"isError":true,"structuredContent":$page}""")))
        assertNull(toolPiece(item("mcp__t3-code__html_render", page, "running")))
        assertNull(toolPiece(item("Bash", page)))
    }

    @Test
    fun `an app, and only of the tool that was called`() {
        val app = """{"t3McpApp":{"attachmentId":"a","server":"claude.ai Asana (Beta)","tool":"go","resourceUri":"ui://x","csp":{"connectDomains":["https://a.b"]}},"result":{"content":[]}}"""
        val shown = toolPiece(item("mcp__claude_ai_Asana_Beta__go", app, "running")) as Piece.Shown
        assertEquals("go", shown.page.app?.tool)
        assertEquals("""{"connectDomains":["https://a.b"]}""", shown.page.app?.csp)
        assertNull(toolPiece(item("mcp__other__go", app)))
        assertNull(toolPiece(item("mcp__claude_ai_Asana_Beta__go", app.replace("ui://x", "https://x"))))
    }

    @Test
    fun `words that were sent, and how high a page is`() {
        assertEquals("**Done**", (toolPiece(item("mcp__t3-code__send_to_user", """{"sentMessage":"**Done**"}""")) as Piece.Sent).text)
        val p = PageRef("a", "t", 300, listOf(320 to 460, 430 to 400, 728 to 300))
        assertEquals(listOf(460, 460, 400, 300, 300), listOf(300, 400, 430, 728, 900).map { p.heightAt(it) })
        assertEquals(300, PageRef("a", "t", 300, emptyList()).heightAt(1))
    }
}
