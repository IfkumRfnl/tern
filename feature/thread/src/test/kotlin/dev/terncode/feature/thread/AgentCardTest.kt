package dev.terncode.feature.thread

import dev.terncode.feature.thread.fake.Make
import dev.terncode.feature.thread.model.AgentBlock
import dev.terncode.feature.thread.model.AgentTone
import dev.terncode.feature.thread.model.Agents
import dev.terncode.feature.thread.model.EntryKind
import dev.terncode.feature.thread.model.FoldBlock
import dev.terncode.feature.thread.model.TailCodec
import dev.terncode.feature.thread.view.ViewChange
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** A helper the agent started is a card of its own, as in T3: how it stands, where, how long, which model, what it said. */
class AgentCardTest {
    private val all = listOf(ViewChange.EVERYTHING)

    private fun helper(status: String = "completed", vararg more: Pair<String, Any?>) = Make.row(
        Make.item(
            "subagent", "g1", "subagentId" to "s1", "prompt" to "Build and test on Windows", "status" to status,
            "childThreadId" to "child-1", "result" to "All **green**. See `Build.ps1`\n- one fix pushed",
            "completedAt" to "2026-06-20T10:31:42.000Z", *more,
        ),
    )

    private val record = Make.subagent(
        "s1", "driver" to "claude", "origin" to "app_owned", "model" to "claude-opus-5-5",
        "modelSelection" to mapOf("instanceId" to "claude", "model" to "claude-opus-5-5", "options" to listOf(mapOf("id" to "effort", "value" to "high"))),
    )

    private fun card(view: TestView) = timeline().apply(view, all).list.entries.first { it.kind == EntryKind.Agent }.blocks.single() as AgentBlock

    @Test
    fun `a finished helper says so, with how long it took, its model, the start of its answer and its thread`() {
        val c = card(TestView(listOf(Make.user("1", "Go"), helper()), subagents = listOf(record))).agent
        assertEquals("Build and test on Windows", c.title)
        assertEquals("Completed", c.status)
        assertEquals(AgentTone.Completed, c.tone)
        assertEquals("31m 42s", c.took)
        assertEquals("Claude · Opus 5.5 · High", c.model)
        assertEquals("All green. See Build.ps1 one fix pushed", c.detail)
        assertEquals("t3-thread://v1/child-1", c.link)
    }

    @Test
    fun `one that works says so, without a time, and one on another machine says where`() {
        val c = card(TestView(listOf(helper("running", "progress" to "Building Debug", "childThreadId" to null, "remoteChild" to mapOf("environmentId" to "e2", "threadId" to "t2", "label" to "DESKTOP"))))).agent
        assertEquals("Working", c.status)
        assertEquals(AgentTone.Working, c.tone)
        assertNull(c.took)
        assertEquals("DESKTOP", c.runsOn)
        assertEquals("Building Debug", c.detail)
        assertEquals("t3-thread://v2/e2/t2", c.link)
        assertNull(c.model)
    }

    @Test
    fun `one that works has a clock from its start and the maker's mark, and its live record goes before the item`() {
        val running = Make.subagent("s1", "driver" to "codex", "model" to "gpt-6.2-sol", "status" to "running", "startedAt" to "2026-06-20T10:00:00.000Z")
        val c = card(TestView(listOf(helper("completed", "completedAt" to null)), subagents = listOf(running))).agent
        assertEquals("Working", c.status)
        assertEquals(java.time.Instant.parse("2026-06-20T10:00:00Z").toEpochMilli(), c.since)
        assertEquals("codex" to "gpt-6.2-sol", c.driver to c.modelId)
        val done = card(TestView(listOf(helper()), subagents = listOf(record))).agent
        assertEquals(0L, done.since)
        val remote = card(TestView(listOf(helper("running", "remoteChild" to mapOf("environmentId" to "e2", "threadId" to "t2", "label" to "Mac"))))).agent
        assertEquals("", remote.driver)
    }

    @Test
    fun `the call that handed the work over is not shown beside its card`() {
        val call = Make.row(Make.item("dynamic_tool", "d1", "toolName" to "mcp__t3-code__delegate_task", "output" to "{\"taskId\":\"s1\"}"))
        val kinds = timeline().apply(TestView(listOf(Make.user("1", "Go"), call, helper()), subagents = listOf(record)), all).list.entries.map { it.kind }
        assertEquals(listOf(EntryKind.User, EntryKind.Agent), kinds)
        val without = timeline().apply(TestView(listOf(Make.user("1", "Go"), call, helper())), all).list.entries.map { it.kind }
        assertEquals(listOf(EntryKind.User, EntryKind.Work, EntryKind.Agent), without)
    }

    @Test
    fun `it folds with its run and comes back from the tail`() {
        val run = Make.run("run-1", "completed", "completedAt" to "2026-06-20T10:00:46.000Z")
        val view = TestView(listOf(Make.user("1", "Go"), helper(), Make.agent("5", "Done.")), runs = listOf(run), subagents = listOf(record))
        val list = timeline(folds = true).apply(view, all).list
        assertEquals(listOf(EntryKind.User, EntryKind.Fold, EntryKind.Prose), list.entries.map { it.kind })
        assertEquals(EntryKind.Agent, list.entries[1].inner.single().kind)
        assertEquals("Worked for 46s", (list.entries[1].blocks.single() as FoldBlock).label)
        val plain = timeline().apply(view, all).list
        val tail = TailCodec.decode(TailCodec.encode(plain, 1))!!
        assertEquals((plain.entries[1].blocks.single() as AgentBlock).agent, (tail.entries[1].blocks.single() as AgentBlock).agent)
    }

    @Test
    fun `titles and model names read as T3's`() {
        assertEquals("Code Reviewer", Agents.titleOf("Subagent: /root/agents/code_reviewer", ""))
        assertEquals("a".repeat(77) + "...", Agents.titleOf(null, "a".repeat(90)))
        assertEquals("Agent", Agents.titleOf(" ", ""))
        assertEquals("Sonnet 5.5", Agents.modelName("claude-sonnet-5-5"))
        assertEquals("gpt-5.5", Agents.modelName("gpt-5.5"))
        assertNull(Agents.detailOf(true, "Child task ended with status completed", null))
    }

    @Test
    fun `the sheet names Claude's driver Claude and previews plain words`() {
        val sheet = Agents.cardOf(Make.subagent("s2", "driver" to "claudeAgent", "model" to "claude-sonnet-4-6", "progress" to "## Asks:\n> **small** _boats_ first, 2 * 3 = 6 in snake_case"))
        assertEquals("Claude · Sonnet 4.6", sheet.model)
        assertEquals("Asks: small boats first, 2 * 3 = 6 in snake_case", sheet.detail)
    }
}
