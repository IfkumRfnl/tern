// Cases ported from T3 Code packages/client-runtime/src/state/threadSubagents.test.ts at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.feature.thread

import dev.terncode.feature.thread.fake.Make
import dev.terncode.feature.thread.model.Agents
import dev.terncode.feature.thread.model.TurnAgents
import dev.terncode.protocol.model.Run
import dev.terncode.protocol.model.Subagent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The agents of a turn, the pill that counts them, the order of the sheet and which of them can be stopped, as in T3. */
class TurnAgentsTest {
    private fun at(seconds: Int) = "2026-06-20T00:00:%02d.000Z".format(seconds)

    private fun agent(id: String, vararg more: Pair<String, Any?>): Subagent = Make.subagent(
        id, "threadId" to "thread-1", "runId" to "run-1", "origin" to "app_owned", "driver" to "codex", "childThreadId" to "thread-$id",
        "prompt" to "Do the thing", "title" to "Worker", "model" to "gpt-5.4", "status" to "running", "startedAt" to at(0), "updatedAt" to at(1), *more,
    )

    private fun run(id: String, status: String, started: Boolean = true): Run =
        Make.run(id, status, "ordinal" to id.removePrefix("run-").toLong(), "startedAt" to if (started) at(0) else null)

    private val finished = run("run-1", "completed")

    private fun ids(runs: List<Run>, agents: List<Subagent>) = TurnAgents.roster(runs, agents)?.subagents?.map { it.id }

    @Test
    fun `keeps finished workflows after a later running turn`() {
        val agents = listOf(
            agent("workflow", "status" to "completed", "workflow" to mapOf("phases" to emptyList<Any>(), "agents" to emptyList<Any>())),
            agent("old", "status" to "completed"),
            agent("recent", "runId" to "run-2", "status" to "running", "updatedAt" to at(9)),
        )
        val turn = TurnAgents.roster(listOf(finished, run("run-2", "running")), agents)
        assertEquals(listOf("recent", "workflow"), turn?.subagents?.map { it.id })
        assertNotNull(TurnAgents.pill(turn))
    }

    @Test
    fun `follow-ups to one thread are one agent, as the task at work stands`() {
        val same = "childThreadId" to "thread-child"
        val turn = TurnAgents.roster(
            listOf(run("run-1", "running")),
            listOf(agent("first", same, "status" to "completed"), agent("works", same, "startedAt" to at(2)), agent("queued", same, "status" to "pending", "startedAt" to at(5)), agent("other")),
        )
        assertEquals(listOf("other", "works"), turn?.subagents?.map { it.id })
        assertEquals("2/2", TurnAgents.pill(turn)?.label)
    }

    @Test
    fun `scopes the roster to the active run and orders it by start time`() {
        val turn = TurnAgents.roster(
            listOf(run("run-0", "completed"), run("run-1", "running")),
            listOf(agent("b", "startedAt" to at(5)), agent("old", "runId" to "run-0", "status" to "completed"), agent("a", "startedAt" to at(2))),
        )
        assertEquals("run-1", turn?.runId)
        assertEquals(listOf("a", "b"), turn?.subagents?.map { it.id })
        assertTrue(turn!!.turnActive)
    }

    @Test
    fun `lists every live agent from earlier turns once no turn is running`() {
        val runs = listOf("run-103", "run-105", "run-107", "run-109").map { run(it, "completed") }
        val turn = TurnAgents.roster(
            runs,
            listOf(
                agent("settled-103", "runId" to "run-103", "status" to "completed", "startedAt" to at(0), "updatedAt" to at(4)),
                agent("bg-103", "runId" to "run-103", "startedAt" to at(1), "updatedAt" to at(5)),
                agent("bg-105", "runId" to "run-105", "startedAt" to at(2), "updatedAt" to at(6)),
                agent("bg-107", "runId" to "run-107", "startedAt" to at(3), "updatedAt" to at(7)),
            ),
        )
        assertEquals(listOf("bg-103", "bg-105", "bg-107"), turn?.subagents?.map { it.id })
        assertEquals("3/3", TurnAgents.pill(turn)?.label)
    }

    @Test
    fun `keeps the active turn's roster and adds a live agent from an earlier turn`() {
        val turn = TurnAgents.roster(
            listOf(run("run-0", "completed"), run("run-1", "running")),
            listOf(
                agent("background", "runId" to "run-0"),
                agent("earlier-done", "runId" to "run-0", "status" to "completed"),
                agent("working", "startedAt" to at(5)),
                agent("done", "status" to "completed", "startedAt" to at(6)),
            ),
        )
        assertEquals("run-1", turn?.runId)
        assertEquals(listOf("background", "working", "done"), turn?.subagents?.map { it.id })
        assertEquals("2/3", TurnAgents.pill(turn)?.label)
        assertEquals("2 of 3 agents working", TurnAgents.pill(turn)?.spoken)
    }

    @Test
    fun `lists a workflow coordinator's members, which carry no run`() {
        val turn = TurnAgents.roster(emptyList(), listOf(agent("member-0", "runId" to null, "startedAt" to at(1)), agent("member-1", "runId" to null, "status" to "completed", "startedAt" to at(2))))
        assertEquals(listOf("member-0", "member-1"), turn?.subagents?.map { it.id })
        assertEquals("1/2", TurnAgents.pill(turn)?.label)
    }

    @Test
    fun `keeps the finished agents reachable while their turn is the latest`() {
        val turn = TurnAgents.roster(listOf(finished), listOf(agent("a", "status" to "completed"), agent("b", "status" to "failed")))
        assertEquals("2 done", TurnAgents.pill(turn)?.label)
        assertEquals("2 agents done", TurnAgents.pill(turn)?.spoken)
    }

    @Test
    fun `drops finished agents from the pill once a later turn ran without any`() {
        assertNull(TurnAgents.pill(TurnAgents.roster(listOf(finished, run("run-2", "completed")), listOf(agent("a", "status" to "completed")))))
    }

    @Test
    fun `keeps the latest turn's agents when an earlier turn's background agent finishes later`() {
        val turn = TurnAgents.roster(
            listOf(finished, run("run-2", "completed")),
            listOf(agent("late", "status" to "completed", "updatedAt" to at(9)), agent("latest", "runId" to "run-2", "status" to "completed", "updatedAt" to at(5))),
        )
        assertEquals(listOf("latest"), turn?.subagents?.map { it.id })
        assertEquals("1 done", TurnAgents.pill(turn)?.label)
        assertEquals(null, TurnAgents.line(TurnAgents.pill(turn)), "finished agents take no line")
    }

    @Test
    fun `a rolled back turn's agents are gone, and no agents is no roster`() {
        assertNull(ids(listOf(run("run-1", "rolled_back")), listOf(agent("a", "status" to "completed"))))
        assertNull(ids(listOf(finished), emptyList()))
    }

    @Test
    fun `the sheet lists the ones at work first and keeps the order within each part`() {
        val turn = TurnAgents.roster(
            listOf(run("run-1", "running")),
            listOf(agent("done-1", "status" to "completed", "startedAt" to at(1)), agent("live-2", "startedAt" to at(2)), agent("done-3", "status" to "failed", "startedAt" to at(3)), agent("live-4", "status" to "waiting", "startedAt" to at(4))),
        )
        val cards = TurnAgents.cards(turn)
        assertEquals(listOf("live-2", "live-4", "done-1", "done-3"), cards.map { it.id })
        assertEquals(listOf("Working", "Waiting", "Completed", "Failed"), cards.map { it.status })
    }

    @Test
    fun `a card of the sheet has its clock while it works and its time when it is done`() {
        val working = Agents.cardOf(agent("w", "startedAt" to "2026-06-20T10:00:00.000Z"))
        assertTrue(working.since > 0L)
        assertNull(working.took)
        val done = Agents.cardOf(agent("d", "status" to "completed", "startedAt" to "2026-06-20T10:00:00.000Z", "completedAt" to "2026-06-20T10:01:05.000Z"))
        assertEquals(0L, done.since)
        assertEquals("1m 05s", done.took)
        assertEquals("t3-thread://v1/thread-d", done.link)
        assertEquals("Subagent", Agents.cardOf(agent("n", "title" to null, "prompt" to "")).title)
    }

    // resolveSubagentStopTarget

    private val stoppable = arrayOf<Pair<String, Any?>>("threadId" to "parent", "childThreadId" to "child", "origin" to "app_owned", "driver" to "codex", "runId" to "run", "nativeTaskRef" to null)

    @Test
    fun `stops the parent task and child of an app-owned pending, running or waiting agent`() {
        for (status in listOf("pending", "running", "waiting")) {
            assertTrue(TurnAgents.canStop(agent("agent", *stoppable, "status" to status)), status)
            assertFalse(TurnAgents.canStop(agent("agent", *stoppable, "status" to status, "childThreadId" to null)), status)
        }
    }

    @Test
    fun `offers no Stop for an idle or finished agent`() {
        for (status in listOf("idle", "completed", "failed", "cancelled", "interrupted")) assertFalse(TurnAgents.canStop(agent("agent", *stoppable, "status" to status)), status)
    }

    private val strong = mapOf("driver" to "claudeAgent", "strength" to "strong", "nativeId" to "native-task")
    private val native = arrayOf<Pair<String, Any?>>(*stoppable, "status" to "running", "origin" to "provider_native", "driver" to "claudeAgent", "childThreadId" to null, "nativeTaskRef" to strong)

    @Test
    fun `targets a supported native task without interrupting its parent run`() {
        assertTrue(TurnAgents.canStop(agent("agent", *native)))
    }

    @Test
    fun `hides native Stop when the task cannot be identified or stopped`() {
        assertFalse(TurnAgents.canStop(agent("agent", *native, "nativeTaskRef" to null)))
        assertFalse(TurnAgents.canStop(agent("agent", *native, "nativeTaskRef" to strong + ("strength" to "weak"))))
        assertFalse(TurnAgents.canStop(agent("agent", *native, "nativeTaskRef" to strong + ("nativeId" to null))))
        assertFalse(TurnAgents.canStop(agent("agent", *native, "runId" to null)))
        assertFalse(TurnAgents.canStop(agent("agent", *native, "status" to "completed")))
        assertFalse(TurnAgents.canStop(agent("agent", *native, "driver" to "codex")))
    }

    @Test
    fun `stops the whole workflow through its own command`() {
        val workflow = "workflow" to mapOf("name" to "Review", "phases" to emptyList<Any>(), "agents" to emptyList<Any>())
        assertTrue(TurnAgents.canStop(agent("agent", *native, workflow)))
        assertFalse(TurnAgents.canStop(agent("agent", *native, workflow, "status" to "waiting")))
        assertFalse(TurnAgents.canStop(agent("agent", *stoppable, "status" to "running", workflow)))
        assertFalse(TurnAgents.canStop(agent("agent", *native, workflow, "nativeTaskRef" to null)))
        assertFalse(TurnAgents.canStop(agent("agent", *native, workflow, "nativeTaskRef" to strong + ("nativeId" to ""))))
    }
}
