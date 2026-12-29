// The first cases are ported from T3 Code packages/client-runtime/src/t3ToolSummary.test.ts at 2fe9f932, MIT, see NOTICE.
package dev.terncode.feature.thread

import dev.terncode.feature.thread.fake.Make
import dev.terncode.feature.thread.model.T3Summaries
import dev.terncode.feature.thread.model.T3Summaries.Call
import dev.terncode.feature.thread.model.T3Summaries.Outcome
import dev.terncode.feature.thread.model.T3Tools
import dev.terncode.feature.thread.model.WorkWords
import dev.terncode.feature.thread.model.stepOf
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** What T3's own tools say of one call and of a group of them, failed, declined and stopped ones too. */
class T3SummariesTest {
    private fun obj(json: String) = Json.parseToJsonElement(json) as JsonObject
    private fun done(input: String, output: String?) = Call(obj(input), output?.let(Json::parseToJsonElement), Outcome.Completed)
    private fun said(action: String, vararg calls: Call) = T3Summaries.summarize(action, calls.toList()).let { it.label to it.failed }

    private fun step(tool: String, status: String = "completed", vararg more: Pair<String, Any?>) =
        stepOf(Make.item("dynamic_tool", "t-$tool-$status", "toolName" to tool, "status" to status, *more))!!

    @Test
    fun `failed and unfinished sends are left out even if the provider reports completed`() {
        val ok = done("""{"threadId":"success"}""", """{"messageId":"ok","threadId":"success"}""")
        val error = done("""{"threadId":"failed"}""", """{"isError":true,"structuredContent":{"threadId":"failed"}}""")
        val failure = done("""{"threadId":"failed"}""", """[{"type":"text","text":"{\"_tag\":\"OrchestratorMcpFailure\"}"}]""")
        val cancelled = Call(obj("""{"threadId":"cancelled"}"""), null, Outcome.Unfinished)
        assertEquals("Sent 1 message to 1 thread" to 2, said("thread-send", ok, error, failure, cancelled))
        assertEquals("Tried to send 1 message to 1 thread" to 1, said("thread-send", error))
    }

    @Test
    fun `a child's failure or a wait's timeout is no failure of the call`() {
        val failedChild = """{"taskId":"task-1","status":"failed","summary":"command not found"}"""
        assertEquals("Delegated 1 task" to 0, said("delegate", done("{}", failedChild), done("{}", failedChild)))
        val checks = Array(4) { done("""{"taskId":"task-1"}""", failedChild) }
        assertEquals("Checked task status 4 times", said("task-status", *checks).first)
        assertEquals("Waited on 1 thread" to 0, said("thread-wait", done("""{"threadId":"thread-1"}""", """{"threadId":"thread-1","timedOut":true}""")))
    }

    @Test
    fun `a call that failed, was declined or stopped says so in its sentence`() {
        val link = "mcp__t3-code__link_pull_request"
        val input = "input" to mapOf("url" to "https://github.com/a/b/pull/38")
        assertEquals("Linked PR #38", step(link, "completed", input).label)
        val failed = step(link, "completed", input, "output" to mapOf("isError" to true))
        assertEquals("Failed to link PR #38", failed.label)
        assertTrue(failed.end.bad)
        assertEquals("Failed to link PR #38", step(link, "failed", input).label)
        assertEquals("Declined to link PR #38", step(link, "cancelled", input, "toolNonExecutionKind" to "declined").label)
        val stopped = step(link, "interrupted", input)
        assertEquals("Stopped linking PR #38", stopped.label)
        assertFalse(stopped.end.bad)
        assertEquals("Linking a pull request", step(link, "running").label)
    }

    @Test
    fun `a pull request is named by its link or number, a GitLab one as a merge request`() {
        assertEquals("MR !7", T3Tools.pullOf(obj("""{"url":"https://gitlab.com/a/b/-/merge_requests/7"}""")))
        assertEquals("PR #12", T3Tools.pullOf(obj("""{"number":12}""")))
        assertNull(T3Tools.pullOf(obj("""{"number":"12"}""")))
        assertNull(T3Tools.pullOf(obj("""{"url":"https://example.com/a"}""")))
    }

    @Test
    fun `the tools that arrived lately have their words`() {
        assertEquals("Removed an MCP server", step("mcp__t3-code__t3_mcp_server_update", "completed", "input" to mapOf("name" to "x", "server" to null)).label)
        assertTrue(step("mcp__t3-code__t3_mcp_servers_read").label.isNotBlank())
        assertEquals("thread-configure", T3Tools.summaryOf("t3_thread_configure", obj("""{"modelSelection":{}}""")))
        assertEquals("thread-configuration", T3Tools.summaryOf("t3_thread_configure", obj("""{"runtimeMode":"x"}""")))
        assertEquals("schedule-update", T3Tools.summaryOf("schedule_task", obj("""{"scheduledTaskId":"s"}""")))
    }

    @Test
    fun `a group with a failed call says so to the screen reader`() {
        val link = "mcp__t3-code__link_pull_request"
        val ok = step(link, "completed", "input" to mapOf("number" to 1))
        val bad = step(link, "failed", "input" to mapOf("number" to 2))
        assertFalse(WorkWords.said(listOf(ok)).failed)
        assertTrue(WorkWords.said(listOf(ok, bad)).failed)
    }
}
