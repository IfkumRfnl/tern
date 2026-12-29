package dev.terncode.feature.thread

import dev.terncode.feature.thread.model.Grouping
import dev.terncode.feature.thread.model.Piece
import dev.terncode.feature.thread.model.Step
import dev.terncode.feature.thread.model.StepEnd
import dev.terncode.feature.thread.model.StepKind
import dev.terncode.protocol.model.AssistantMessageItem
import dev.terncode.protocol.model.DynamicToolItem
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ChosenTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun prose(id: String, run: String) = Piece.Prose(json.decodeFromString(AssistantMessageItem.serializer(), """{"id":"$id","threadId":"t","runId":"$run","type":"assistant_message","status":"completed","messageId":"$id","text":"x","ordinal":1,"updatedAt":"2026-12-01T00:00:00Z"}"""))

    private fun work(id: String, bad: Boolean) = Piece.Work(Step(json.decodeFromString(DynamicToolItem.serializer(), """{"id":"$id","threadId":"t","type":"dynamic_tool","status":"completed","ordinal":1,"updatedAt":"2026-12-01T00:00:00Z"}"""), StepKind.Run, id, StepEnd(bad = bad), emptyList()))

    @Test
    fun `what each choice leaves`() {
        val all = listOf(prose("a", "1"), work("w", false), work("x", true), prose("b", "1"), prose("c", "2"))
        fun left(t: ToolVisibility) = Grouping.chosen(all, t).filter { it !is Piece.Hidden }.map { all.indexOf(it) }
        assertEquals(listOf(0, 1, 2, 3, 4), left(ToolVisibility.All))
        assertEquals(listOf(0, 2, 3, 4), left(ToolVisibility.Failed))
        assertEquals(listOf(0, 3, 4), left(ToolVisibility.None))
        assertEquals(listOf(3, 4), left(ToolVisibility.Answers))
    }
}
