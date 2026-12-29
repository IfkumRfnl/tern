package dev.terncode.feature.thread

import dev.terncode.feature.thread.model.Piece
import dev.terncode.feature.thread.model.homeWidgetId
import dev.terncode.feature.thread.model.toolPiece
import dev.terncode.protocol.model.DynamicToolItem
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class HomeWidgetPieceTest {
    private fun widget(tool: String, output: String): String? = (toolPiece(
        Json { ignoreUnknownKeys = true }.decodeFromString(
            DynamicToolItem.serializer(),
            """{"id":"i","threadId":"t","type":"dynamic_tool","status":"completed","toolName":"$tool","output":$output,"ordinal":1,"updatedAt":"2026-12-01T00:00:00Z"}""",
        ),
    ) as? Piece.Shown)?.page?.homeWidgetId

    @Test
    fun `the card of a widget comes only from the tool that sets one`() {
        val answer = """{"structuredContent":{"widget":{"id":"home-widget:1","title":"T"}}}"""
        assertEquals("home-widget:1", widget("mcp__t3-code__t3_widget_set", answer))
        assertEquals("home-widget:1", widget("execute", """{"homeWidgetId":"home-widget:1"}"""))
        assertNull(widget("mcp__other__get", answer))
        assertNull(widget("mcp__t3-code__t3_widget_set", """{"widget":{"id":{"x":1}}}"""))
    }
}
