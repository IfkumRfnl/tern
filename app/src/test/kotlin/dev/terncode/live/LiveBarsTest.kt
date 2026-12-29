package dev.terncode.live

import dev.terncode.feature.composer.sync.ServerCatalog
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.thread.model.GoalOrder
import dev.terncode.feature.thread.model.LineOrder
import dev.terncode.feature.thread.view.LineAction
import dev.terncode.feature.thread.view.StoredTail
import dev.terncode.feature.thread.view.TailStore
import dev.terncode.feature.thread.view.ThreadAction
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/** The bars above the run strip, from the machine's rows and the thread: a child that asks, the goal, the turn's agents. */
class LiveBarsTest {
    @TempDir
    lateinit var directory: Path
    private val rigs = ArrayList<Rig>()

    @AfterEach
    fun close() = rigs.forEach { runCatching { it.close() } }

    private object NoTails : TailStore {
        override fun read() = null
        override fun write(tail: StoredTail) = Unit
    }

    private val goal = """"goal":{"objective":"Ship the release","status":"paused","tokensUsed":1500,"checks":2},"modelSelection":{"instanceId":"ternFake","model":"tern-fast"}"""
    private val child = PlayedMachine.row(
        "c",
        """"lineage":{"parentThreadId":"t","relationshipToParent":"subagent"},"creationSource":"mcp","activityRunStatus":"running",${PlayedMachine.asks("q", "user_input")}""",
    )

    private val agent = """{"id":"s1","threadId":"t","runId":"r1","origin":"app_owned","driver":"codex","providerInstanceId":"codex","childThreadId":"c","prompt":"Check the build","status":"running","startedAt":"2026-06-20T00:00:00.000Z","updatedAt":"2026-06-20T00:00:01.000Z"}"""

    private fun window(run: String) =
        """{"kind":"snapshot","snapshotSequence":5,"projection":{"thread":{"id":"t","projectId":"p","title":"T t","modelSelection":{"instanceId":"ternFake","model":"tern-fast"},"runtimeMode":"approval-required","interactionMode":"default","createdAt":"2026-06-01T00:00:00.000Z","updatedAt":"2026-06-20T00:00:00.000Z"},"runs":[{"id":"r1","threadId":"t","ordinal":1,"status":"$run","requestedAt":"2026-06-20T00:00:00.000Z","startedAt":"2026-06-20T00:00:00.000Z"}],"subagents":[$agent],"messages":[],"runtimeRequests":[],"turnItems":[],"visibleTurnItems":[],"updatedAt":"u"},"hasMoreHistory":false}"""

    private fun open(vararg rows: String, run: String = "completed"): Pair<Rig, LiveThread> {
        val rig = Rig(directory.toFile()).also { rigs += it }.live(*rows)
        val thread = rig.onMain { LiveThread(rig.backend, ThreadKey("env", "t"), NoTails, isNew = false) }
        thread.watch { _, _ -> }
        rig.until("looked at") { "t" in rig.played.threads }
        rig.played.thread("t", window(run), PlayedMachine.SYNCED)
        rig.until("live") { !thread.frame.value.behind && thread.frame.value.bars.agents != null }
        return rig to thread
    }

    @Test
    fun `a child that asks has the bar, and the turn's agent is counted and listed with its Stop`() {
        val (rig, thread) = open(PlayedMachine.row("t", goal), child, run = "running")
        rig.until("asked") { thread.frame.value.bars.child != null }
        val bars = thread.frame.value.bars
        assertEquals("Subagent needs input", bars.child?.label)
        assertEquals("Open question from T c", bars.child?.spoken)
        assertEquals("c", bars.child?.threadId)
        assertNull(bars.goal, "the child goes first")
        assertEquals("1/1", bars.agents?.label)
        val card = bars.roster.single()
        assertEquals(listOf("s1", "Check the build", "Working", "t3-thread://v1/c"), listOf(card.id, card.title, card.status, card.link))
        assertTrue(card.canStop)
    }

    @Test
    fun `the goal stands with its counts, and Clear goes out as a message of its own with the thread's model`() {
        val (rig, thread) = open(PlayedMachine.row("t", goal))
        rig.until("goal") { thread.frame.value.bars.goal != null }
        val bar = thread.frame.value.bars.goal!!
        assertEquals("Goal paused", bar.words.title)
        assertEquals("2k tokens · 2 checks", bar.words.usage)
        assertEquals(listOf(GoalOrder.Resume, GoalOrder.Clear), bar.orders)
        assertEquals("1/1", thread.frame.value.bars.agents?.label, "a live agent of a turn that is over still counts")
        rig.onMain { thread.dispatch(ThreadAction.Goal(GoalOrder.Clear)) }
        rig.until("sent") { rig.played.sent.any { type(it.command.payload) == "message.dispatch" } }
        val sent = ServerCatalog.parse(rig.played.sent.last { type(it.command.payload) == "message.dispatch" }.command.payload)
        assertEquals("/goal clear", (sent["text"] as JsonPrimitive).content)
        assertEquals("ternFake", ((sent["modelSelection"] as JsonObject)["instanceId"] as JsonPrimitive).content)
    }

    @Test
    fun `a settled thread says so at its end, and its Un-settle sends thread unsettle`() {
        val (rig, thread) = open(PlayedMachine.row("t", """"settledOverride":"settled","settledAt":"2026-06-20T00:00:02.000Z""""))
        rig.until("line") { thread.frame.value.bars.lines.any { it.order == LineOrder.Unsettle } }
        val (agents, line) = thread.frame.value.bars.lines
        assertEquals("1 agent working", agents.label)
        assertEquals(LineOrder.Unsettle, line.order)
        rig.onMain { thread.dispatch(LineAction(line.order)) }
        rig.until("sent") { rig.played.sent.any { type(it.command.payload) == "thread.unsettle" } }
    }

    private fun type(payload: String) = (ServerCatalog.parse(payload)["type"] as JsonPrimitive).contentOrNull
}
