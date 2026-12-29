// The child-input cases are ported from T3 Code packages/client-runtime/src/state/threadShell.test.ts at 2fe9f932 (MIT,
// see NOTICE); the goal words follow threadExecution.ts (presentProviderGoal) and orchestrationTimingCopy.ts there.
package dev.terncode.feature.thread

import dev.terncode.feature.thread.model.AgentsPill
import dev.terncode.feature.thread.model.BarInputs
import dev.terncode.feature.thread.model.Bars
import dev.terncode.feature.thread.model.ChildInputs
import dev.terncode.feature.thread.model.Goal
import dev.terncode.feature.thread.model.GoalOrder
import dev.terncode.feature.thread.model.Goals
import dev.terncode.protocol.decode.direct.DirectDecoder
import dev.terncode.protocol.model.ShellThread
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The bars above the run strip: a child that asks, the goal and its counts, and which of them stands, as T3 has them. */
class ThreadBarsTest {
    private fun json(v: Any?): JsonElement = when (v) {
        null -> JsonNull
        is Number -> JsonPrimitive(v)
        is Boolean -> JsonPrimitive(v)
        is Map<*, *> -> JsonObject(v.entries.associate { (k, x) -> k.toString() to json(x) })
        else -> JsonPrimitive(v.toString())
    }

    private val root = mapOf("id" to "root", "projectId" to "p", "title" to "Root", "status" to "running")

    private fun child(id: String, parent: String, vararg more: Pair<String, Any?>): Map<String, Any?> = mapOf(
        "id" to id, "projectId" to "p", "title" to "Child $id", "creationSource" to "mcp", "status" to "running", "activityRunStatus" to "running",
        "lineage" to mapOf("parentThreadId" to parent, "relationshipToParent" to "subagent"),
        "pendingRuntimeRequest" to mapOf("id" to "question", "kind" to "user_input", "createdAt" to "2026-06-20T00:00:00.000Z"),
    ) + more

    /** As the machine sends them, through the reader the app uses: it tells an absent activity run from a null one. */
    private fun shell(vararg threads: Map<String, Any?>): List<ShellThread> =
        DirectDecoder.shellPage(Json.encodeToString(JsonElement.serializer(), JsonObject(mapOf("threads" to kotlinx.serialization.json.JsonArray(threads.map(::json))))))

    private fun asking(vararg threads: Map<String, Any?>) = ChildInputs.of(shell(*threads), "root").map { it.threadId }

    @Test
    fun `keeps a live subagent question inside the parent until its run ends`() {
        val c = child("child", "root")
        assertEquals(listOf("child"), asking(root, c))
        assertEquals(listOf("child"), asking(root, c + ("status" to "queued")))
        assertEquals(emptyList<String>(), asking(root, c + mapOf("status" to "completed", "activityRunStatus" to null)))
        assertEquals(emptyList<String>(), asking(root, c - "activityRunStatus" + ("status" to "completed")), "an older server: the thread's own status")
        assertEquals(listOf("child"), asking(root, c - "activityRunStatus"))
    }

    @Test
    fun `rolls a side chat's questions and approvals up to its parent`() {
        val side = child("side-chat", "root", "lineage" to mapOf("parentThreadId" to "root", "relationshipToParent" to "fork", "sideChat" to true), "creationSource" to "user")
        assertEquals("Side chat needs input", ChildInputs.title(ChildInputs.of(shell(root, side), "root")))
        val approving = side + ("pendingRuntimeRequest" to mapOf("id" to "ask", "kind" to "command", "createdAt" to "2026-06-20T00:00:00.000Z"))
        assertEquals("Side chat needs approval", ChildInputs.title(ChildInputs.of(shell(root, approving), "root")))
        assertEquals(emptyList<String>(), asking(root, side + ("pendingRuntimeRequest" to null)))
    }

    @Test
    fun `a nested subagent that waits for approval is found under the root`() {
        val review = child("review", "root", "pendingRuntimeRequest" to null)
        val helper = child("review-helper", "review", "pendingRuntimeRequest" to mapOf("id" to "cat-file", "kind" to "command", "createdAt" to "2026-06-20T00:00:00.000Z"))
        val found = ChildInputs.of(shell(root, review, helper), "root")
        assertEquals(listOf("review-helper"), found.map { it.threadId })
        assertEquals("Subagent needs approval", ChildInputs.title(found))
        assertEquals("Open approval from Child review-helper", ChildInputs.bar(found)?.spoken)
    }

    @Test
    fun `a provider's own subagent asks on its parent, and a sign-in is nobody's question`() {
        assertEquals(emptyList<String>(), asking(root, child("native", "root", "creationSource" to "provider")))
        assertEquals(emptyList<String>(), asking(root, child("auth", "root", "pendingRuntimeRequest" to mapOf("id" to "a", "kind" to "auth_refresh", "createdAt" to "2026-06-20T00:00:00.000Z"))))
        assertEquals(emptyList<String>(), asking(root, child("elsewhere", "other-root")))
    }

    @Test
    fun `the title counts the children and says what they need`() {
        val two = ChildInputs.of(shell(root, child("a", "root"), child("b", "root")), "root")
        assertEquals("2 subagents need input", ChildInputs.title(two))
        val bar = ChildInputs.bar(two)!!
        assertEquals("Open question from Child a", bar.spoken)
        assertEquals("a", bar.threadId)
        val mixed = ChildInputs.of(shell(root, child("a", "root"), child("b", "root", "pendingRuntimeRequest" to mapOf("id" to "x", "kind" to "file_change", "createdAt" to "2026-06-20T00:00:00.000Z"))), "root")
        assertEquals("2 subagents need you", ChildInputs.title(mixed))
    }

    // The goal

    @Test
    fun `goal tokens and times are written as T3 writes them`() {
        assertEquals(listOf("999", "1k", "2k", "999k", "1m", "1.3m", "12m"), listOf(999L, 1_000L, 1_500L, 999_499L, 999_600L, 1_250_000L, 12_000_000L).map(Goals::tokens))
        assertEquals(listOf("1ms", "1.2s", "2s", "10s", "59s", "1m 0s", "1h 2m 3s", "2h 5s", "3h"), listOf(1L, 1_234L, 2_000L, 9_999L, 59_400L, 59_500L, 3_723_000L, 7_205_000L, 10_800_000L).map(Goals::duration))
    }

    @Test
    fun `a goal says how it stands and what it used`() {
        val goal = Goal("Ship the release", "active", tokensUsed = 12_400, tokenBudget = 50_000, timeUsedSeconds = 200, checks = 2)
        val set = Goals.present(goal, working = false)
        assertEquals("Goal set", set.title)
        assertEquals("12k / 50k tokens · 3m 20s · 2 checks", set.usage)
        assertFalse(set.canResume)
        assertEquals("Pursuing goal", Goals.present(goal, working = true).title)
        val paused = Goals.present(Goal("x", "paused", tokensUsed = 900, timeUsedSeconds = 59, checks = 1), working = false)
        assertEquals("Goal paused", paused.title)
        assertEquals("900 tokens · 1 check", paused.usage)
        assertTrue(paused.canResume)
        assertNull(Goals.present(Goal("x", "complete", tokensUsed = 0), working = false).usage)
        assertFalse(Goals.present(Goal("x", "complete"), working = false).canResume)
    }

    @Test
    fun `Resume waits for a quiet thread and is not offered for Claude, and Antigravity takes no orders`() {
        val paused = Goals.present(Goal("x", "budget_limited"), working = false)
        assertEquals(listOf(GoalOrder.Resume, GoalOrder.Clear), Goals.orders(paused, "codex", busy = false))
        assertEquals(listOf(GoalOrder.Clear), Goals.orders(paused, "codex", busy = true))
        assertEquals(listOf(GoalOrder.Clear), Goals.orders(paused, "claudeAgent", busy = false))
        assertEquals(emptyList<GoalOrder>(), Goals.orders(paused, "antigravity", busy = false))
        assertEquals("/goal resume", GoalOrder.Resume.command)
        assertEquals("/goal clear", GoalOrder.Clear.command)
    }

    @Test
    fun `a goal is read from the row, and one this app cannot read is none`() {
        val read = Goals.parse(json(mapOf("objective" to "  Ship it ", "status" to "blocked", "tokensUsed" to 5, "tokenBudget" to null, "checks" to 3, "lastCheck" to "ok")))
        assertEquals(Goal("Ship it", "blocked", tokensUsed = 5, checks = 3), read)
        assertNull(Goals.parse(json(mapOf("objective" to "x", "status" to "dreaming"))))
        assertNull(Goals.parse(json(mapOf("objective" to " ", "status" to "active"))))
        assertNull(Goals.parse(JsonNull))
    }

    // Which bar stands

    private val pill = AgentsPill("1/2", "1 of 2 agents working")
    private val goal = Goal("Ship it", "paused")

    private fun bars(stopping: Boolean = false, asking: Boolean = false, children: Boolean = true) = Bars.of(
        BarInputs(goal, "codex", busy = false, stopping = stopping, asking = asking, children = if (children) ChildInputs.of(shell(root, child("c", "root")), "root") else emptyList(), agents = pill, roster = emptyList()),
    )

    @Test
    fun `a child that asks goes before the goal, and a Stop or the thread's own question leaves no bar`() {
        assertEquals("Subagent needs input", bars().child?.label)
        assertNull(bars().goal)
        assertEquals("Goal paused", bars(children = false).goal?.words?.title)
        assertEquals("Goal paused: Ship it", bars(children = false).goal?.spoken)
        for (b in listOf(bars(stopping = true), bars(asking = true))) {
            assertNull(b.child)
            assertNull(b.goal)
            assertEquals(pill, b.agents)
            assertTrue(b.isEmpty)
        }
    }
}
