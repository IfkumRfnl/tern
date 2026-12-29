package dev.terncode.feature.thread

import dev.terncode.feature.thread.fake.Make
import dev.terncode.feature.thread.model.ActsBlock
import dev.terncode.feature.thread.model.EntryKind
import dev.terncode.feature.thread.model.FoldBlock
import dev.terncode.feature.thread.model.LiveRow
import dev.terncode.feature.thread.model.LiveWords
import dev.terncode.feature.thread.model.TailCodec
import dev.terncode.feature.thread.model.Rendered
import dev.terncode.feature.thread.model.stamp
import dev.terncode.feature.thread.model.stepOf
import dev.terncode.feature.thread.view.ViewChange
import dev.terncode.protocol.model.Run
import dev.terncode.protocol.model.TimelineRow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.ZoneOffset

/** The line and the row of a run that goes on, and the runs its subagents wake (T3 threadFeed.ts at bd8b92385). */
class LiveRunTest {
    private val all = listOf(ViewChange.EVERYTHING)
    private val going = Make.run("run-1", "running", "ordinal" to 1, "userMessageId" to "msg-1")

    private fun shown(rows: List<TimelineRow>, vararg runs: Run): Rendered = timeline(folds = true).apply(TestView(rows, runs = runs.toList()), all)

    private fun agent(id: String, status: String, vararg more: Pair<String, Any?>) =
        Make.row(Make.item("subagent", id, "subagentId" to "task-$id", "childThreadId" to "child-$id", "prompt" to "Review", "status" to status, *more))

    @Test
    fun `a run that goes on has a line above its work only where agents stand for that work`() {
        val rows = listOf(Make.user("1", "Go"), Make.agent("2", "Looking."), Make.command("3", "ls"))
        val t = timeline(folds = true)
        assertEquals(listOf("m:msg-1", "m:msg-2", "w:3"), t.apply(TestView(rows, runs = listOf(going)), all).list.entries.map { it.key })
        val live = t.apply(TestView(rows + agent("a", "running"), runs = listOf(going)), all).list
        val fold = live.entries.single { it.key == "f:run-1" }.blocks.single() as FoldBlock
        assertEquals("Show work", fold.words)
        val done = rows + Make.agent("4", "Done.")
        val list = t.apply(TestView(done, runs = listOf(Make.run("run-1", "completed", "ordinal" to 1, "userMessageId" to "msg-1"))), all).list
        assertEquals(listOf("m:msg-1", "f:run-1", "m:msg-4"), list.entries.map { it.key })
        assertTrue((TailCodec.decode(TailCodec.encode(live, 1))!!.entries.single { it.key == "f:run-1" }.blocks.single() as FoldBlock).live)
    }

    @Test
    fun `the row at the end says what nothing else in the list does`() {
        val go = Make.user("1", "Go")
        assertEquals(LiveRow("Thinking"), shown(listOf(go), going).run!!.live)
        assertEquals(LiveRow("Thinking"), shown(listOf(go, Make.agent("2", "Looking.")), going).run!!.live)
        assertEquals(LiveRow("Writing"), shown(listOf(go, Make.agent("2", "Look", streaming = true)), going).run!!.live)
        assertNull(shown(listOf(go, Make.command("2", "ls")), going).run!!.live)
        assertNull(shown(listOf(go), Make.run("run-1", "waiting")).run!!.live)
        val asking = TestView(listOf(go), requests = listOf(Make.request("r", "pending")), runs = listOf(going))
        assertNull(timeline(folds = true).apply(asking, all).run!!.live)
        // The agents stand there; once the reply is below them, the row says what is waited for.
        val two = listOf(go, agent("a", "running"), agent("b", "running"))
        assertNull(shown(two, going).run!!.live)
        assertEquals(LiveRow("Waiting on 2 subagents"), shown(two + Make.agent("3", "Both are on it."), going).run!!.live)
    }

    @Test
    fun `a live row names the program that runs, not the lookup queued behind it`() {
        assertEquals("npm", LiveWords.program("bash -lc 'cd web && CI=1 npm test'"))
        assertEquals("rg", LiveWords.program("/usr/bin/rg -n foo | head"))
        assertNull(LiveWords.program("for f in *; do echo \$f; done"))
        assertNull(LiveWords.program("echo \$(date)"))
        val run = stepOf(Make.command("1", "cargo test", "status" to "running").item)!!
        val read = stepOf(Make.item("dynamic_tool", "2", "toolName" to "Read", "input" to mapOf("file_path" to "a.kt"), "status" to "running"))!!
        assertEquals("Running cargo", LiveWords.of(LiveWords.latest(listOf(run, read))!!).text)
        val said = stepOf(Make.command("3", "cargo test", "description" to "Run the tests", "status" to "running").item)!!
        assertEquals("Run the tests" to "Running · Run the tests", said.label to LiveWords.of(said).text)
        assertEquals("Checking the lock", LiveWords.thought("**Reading files**\n\nfoo\n\n**Checking the lock**\n\nThe lo"))
        assertEquals("I need the file.", LiveWords.thought("I need the file. Then I go on"))
    }

    private fun woken(id: String, run: String, task: String) = Make.row(
        Make.item("notification", id, "runId" to run, "summary" to "Agent finished", "outcome" to "completed", "source" to mapOf("kind" to "delegated_task", "taskIds" to listOf(task))),
    )

    private fun said(id: String, run: String, text: String) = Make.row(Make.item("assistant_message", id, "messageId" to "msg-$id", "text" to text, "runId" to run))

    @Test
    fun `a settled run that a subagent woke folds into the turn that started it`() {
        val rows = listOf(Make.user("1", "Go"), agent("a", "completed"), said("2", "run-1", "It is on its way."), woken("n", "run-2", "task-a"), said("3", "run-2", "All reviewed."))
        val one = Make.run("run-1", "completed", "ordinal" to 1, "completedAt" to "2026-06-20T10:00:10.000Z")
        val two = Make.run("run-2", "completed", "ordinal" to 2, "startedAt" to "2026-06-20T11:00:00.000Z", "completedAt" to "2026-06-20T11:00:05.000Z")
        val list = shown(rows, one, two).list
        assertEquals(listOf("m:msg-1", "f:run-1", "m:msg-3"), list.entries.map { it.key })
        // The hour of waiting is no time it worked.
        val fold = list.entries[1].blocks.single() as FoldBlock
        assertEquals("Worked for 15s" to "1 agent", fold.label to fold.agents!!.label)
        // While it answers, and for a task of another turn, it stands by itself.
        val answers = shown(rows, one, Make.run("run-2", "running", "ordinal" to 2)).list.entries.map { it.key }
        assertTrue("n:n" in answers && "m:msg-3" in answers, answers.toString())
        val other = rows.map { if (it.item.id == "n") woken("n", "run-2", "task-x") else it }
        assertTrue("n:n" in shown(other, one, two).list.entries.map { it.key })
    }

    @Test
    fun `an agent that failed is not folded away`() {
        val rows = listOf(Make.user("1", "Go"), Make.command("c", "ls"), agent("a", "failed"), Make.agent("2", "Done."))
        assertEquals(listOf(EntryKind.User, EntryKind.Fold, EntryKind.Agent, EntryKind.Prose), shown(rows, Make.run("run-1", "completed")).list.entries.map { it.kind })
    }

    @Test
    fun `compactions that stand together are one, and an async note has no footer`() {
        fun compaction(id: String, status: String) = Make.row(Make.item("compaction", id, "status" to status))
        val done = Make.run("run-1", "completed")
        val go = Make.user("1", "Go")
        assertEquals(listOf("m:msg-1", "n:b"), shown(listOf(go, compaction("a", "completed"), compaction("b", "completed")), done).list.entries.map { it.key })
        assertEquals(3, shown(listOf(go, compaction("a", "failed"), compaction("b", "completed")), done).list.entries.size)
        val note = Make.row(Make.item("assistant_message", "n", "messageId" to "msg-n", "text" to "By the way", "delivery" to "async"))
        val list = shown(listOf(go, Make.agent("2", "Done."), note), done).list
        assertEquals(listOf(true, true, false), list.entries.map { e -> e.blocks.any { it is ActsBlock } })
    }

    @Test
    fun `a time of another day has its day, also when the day changes while the thread is open`() {
        var day = LocalDate.of(2026, 6, 20)
        val t = timeline(today = { day })
        val view = TestView(listOf(Make.user("1", "Go")))
        fun time() = (t.apply(view, listOf(ViewChange())).list.entries.single().blocks.last() as ActsBlock).time
        assertEquals("10:00 AM", time())
        day = day.plusDays(1)
        assertTrue(time().endsWith(" 10:00 AM") && time().contains("20"), time())
        assertTrue(stamp(0, ZoneOffset.UTC, day).contains("1970"))
    }
}
