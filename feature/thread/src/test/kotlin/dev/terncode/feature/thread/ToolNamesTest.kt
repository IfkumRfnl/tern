package dev.terncode.feature.thread

import dev.terncode.feature.thread.fake.Make
import dev.terncode.feature.thread.model.StepKind
import dev.terncode.feature.thread.model.T3Tools
import dev.terncode.feature.thread.model.plainName
import dev.terncode.feature.thread.model.stepOf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** Tools in words, as T3 shows them, not by the names providers give them. */
class ToolNamesTest {
    private fun label(tool: String, status: String = "completed", vararg more: Pair<String, Any?>) =
        stepOf(Make.item("dynamic_tool", "t", "toolName" to tool, "status" to status, *more))!!.label

    @Test
    fun `T3's own tools say what they did, and what they do while they run`() {
        assertEquals("Listed linked environments", label("mcp__t3-code__t3_environment_links"))
        assertEquals("Listing linked environments", label("mcp__t3-code__t3_environment_links", "running"))
        assertEquals("Read a T3 thread", label("t3-code.t3_thread_read"))
        assertEquals("Delegated a child task", label("mcp__t3_code_direct__delegate_task"))
        // A thread search is not taken for a file search.
        assertEquals(StepKind.Tool, stepOf(Make.item("dynamic_tool", "t", "toolName" to "mcp__t3-code__t3_thread_search"))!!.kind)
    }

    @Test
    fun `a tool with several actions says the one it did`() {
        assertEquals("Clicked in the preview browser", label("mcp__t3-code__preview_act", "completed", "input" to mapOf("action" to "click")))
        assertEquals("Searched pull requests", label("mcp__t3-code__pull_request_list", "completed", "input" to mapOf("query" to "fold")))
    }

    @Test
    fun `another server's tool is in words, and is not taken for T3's`() {
        assertNull(T3Tools.nameOf("mcp__other__t3_thread_read"))
        assertEquals("Search threads", plainName("mcp__claude_ai_Gmail__search_threads"))
        assertEquals("Get file contents", plainName("mcp__github__getFileContents"))
        assertEquals("Run the linter", plainName("run the linter"))
    }
}
