package dev.terncode.feature.thread

import dev.terncode.feature.thread.fake.Make
import dev.terncode.feature.thread.model.ActsBlock
import dev.terncode.feature.thread.model.AnswersBlock
import dev.terncode.feature.thread.model.CodeBlock
import dev.terncode.feature.thread.model.EntryKind
import dev.terncode.feature.thread.model.ListDelta
import dev.terncode.feature.thread.model.NoteBlock
import dev.terncode.feature.thread.model.NoteMark
import dev.terncode.feature.thread.model.RBlock
import dev.terncode.feature.thread.model.RenderList
import dev.terncode.feature.thread.model.StepLine
import dev.terncode.feature.thread.model.TableBlock
import dev.terncode.feature.thread.model.TextBlock
import dev.terncode.feature.thread.model.WorkBlock
import dev.terncode.feature.thread.model.commandText
import dev.terncode.feature.thread.model.workedWords
import dev.terncode.feature.thread.view.Queued
import dev.terncode.feature.thread.view.RowsMoved
import dev.terncode.feature.thread.view.ViewChange
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random

class TimelineTest {
    private val all = listOf(ViewChange.EVERYTHING)

    private fun blocks(list: RenderList): List<RBlock> = (0 until list.size).map { list[it] }

    @Test
    fun `work between two pieces of prose is one line`() {
        val rows = listOf(
            Make.user("1", "Fix it"), Make.think("2", "Looking"), Make.command("3", "bash -lc 'pnpm test'", "exitCode" to 1),
            Make.edit("4", "src/a.ts", "@@ -1 +1 @@\n-a\n+b"), Make.edit("5", "src/a.ts"), Make.agent("6", "Done"), Make.command("7", "ls"),
        )
        val r = timeline().apply(TestView(rows), all)
        assertEquals(listOf(EntryKind.User, EntryKind.Work, EntryKind.Prose, EntryKind.Work), r.list.entries.map { it.kind })
        val work = (r.list.entries[1].blocks.single() as WorkBlock).work
        assertEquals("Ran 1 command and changed 1 file" to " · 2s", workedWords(work))
        val steps = r.list.entries[1].steps
        assertEquals("pnpm test", steps[1].label)
        assertEquals("exit 1", steps[1].end.text)
        assertTrue(steps[1].end.bad)
        assertEquals(1 to 1, steps[2].end.added to steps[2].end.removed)
    }

    @Test
    fun `work of another run is another line and hidden rows do not part one`() {
        val other = Make.row(Make.item("command_execution", "3", "input" to "b", "runId" to "run-2"))
        val rows = listOf(Make.command("1", "a"), Make.row(Make.item("checkpoint", "x", "checkpointId" to "c", "scopeId" to "s")), Make.command("2", "a"), other)
        val list = timeline().apply(TestView(rows), all).list
        assertEquals(listOf(listOf("1", "2"), listOf("3")), list.entries.map { e -> e.steps.map { it.id } })
    }

    @Test
    fun `work that is not loaded counts as what it stands for`() {
        val anchor = Make.row(Make.item("command_execution", "1", "input" to "a", "deferredWork" to mapOf("cursor" to "c", "itemCount" to 12, "lastOrdinal" to 40)))
        val list = timeline().apply(TestView(listOf(anchor, Make.agent("2", "x"))), all).list
        assertEquals(12, (list.entries[0].blocks[0] as WorkBlock).work.steps)
    }

    @Test
    fun `only the last group of the active run is running`() {
        val rows = listOf(Make.user("1", "Go"), Make.command("2", "a"), Make.agent("3", "Then"), Make.command("4", "cargo test", "status" to "running"))
        val r = timeline().apply(TestView(rows, runs = listOf(Make.run())), all)
        val heads = blocks(r.list).filterIsInstance<WorkBlock>()
        assertNull(heads[0].work.running)
        assertEquals(StepLine("Running cargo"), heads[1].work.running)
        assertEquals(StepLine("Running cargo"), r.run!!.line)
        val done = timeline().apply(TestView(rows, runs = listOf(Make.run(status = "completed"))), all)
        assertNull(done.run)
        assertNull(blocks(done.list).filterIsInstance<WorkBlock>().last().work.running)
    }

    @Test
    fun `a run that ends changes the line of its work without a word about the row`() {
        val rows = listOf(Make.command("1", "a"))
        val t = timeline()
        val a = t.apply(TestView(rows, runs = listOf(Make.run())), all)
        val b = t.apply(TestView(rows, runs = listOf(Make.run(status = "completed"))), listOf(ViewChange()))
        assertNull((b.list[0] as WorkBlock).work.running)
        assertEquals(1, t.made)
        assertTrue(ListDelta.between(a.list, b.list).let { it.sameItems && it.changed.size == 1 })
    }

    @Test
    fun `actions stand under the end of a turn only`() {
        // Each turn is a run of its own.
        val second = Make.row(Make.item("assistant_message", "6", "messageId" to "msg-6", "text" to "three", "runId" to "run-2"))
        val rows = listOf(Make.user("1", "a"), Make.agent("2", "one"), Make.command("3", "x"), Make.agent("4", "two"), Make.user("5", "b", "runId" to "run-2"), second)
        val idle = timeline().apply(TestView(rows), all)
        assertEquals(listOf("msg-4", "msg-6"), blocks(idle.list).filterIsInstance<ActsBlock>().filter { !it.user }.map { it.messageId })
        assertEquals("10:00 AM", blocks(idle.list).filterIsInstance<ActsBlock>().first { !it.user }.time)
        val busy = timeline().apply(TestView(rows, runs = listOf(Make.run("run-1", "completed"), Make.run("run-2"))), all)
        assertEquals(listOf("msg-4"), blocks(busy.list).filterIsInstance<ActsBlock>().filter { !it.user }.map { it.messageId })
        // As T3's: under every message of the user, its time and copy, at the right.
        assertEquals(listOf("msg-1", "msg-5"), blocks(idle.list).filterIsInstance<ActsBlock>().filter { it.user }.map { it.messageId })
    }

    @Test
    fun `rooms between entries are as designed`() {
        val rows = listOf(Make.user("1", "a"), Make.agent("2", "p\n\n# h\n\n- x\n- y\n\n```\nc\n```\n\nq"), Make.command("3", "x"), Make.agent("4", "two"), Make.user("5", "b"))
        val list = timeline().apply(TestView(rows), all).list
        assertEquals(listOf(0f, 16f, 20f, 12f, 3f, 14f, 14f, 2f, 2f, 20f), blocks(list).filter { it !is ActsBlock }.map { it.top })
    }

    @Test
    fun `a streamed message changes its last block only`() {
        val text = STREAMED
        val rows = ArrayList(listOf(Make.user("1", "Go"), Make.command("2", "a")))
        val t = timeline()
        t.apply(TestView(rows, runs = listOf(Make.run())), all)
        var list = t.apply(TestView(rows + Make.agent("3", text.take(3), true), runs = listOf(Make.run())), listOf(ViewChange(moved = listOf(RowsMoved(2, 0, 1))))).list
        var at = 3
        var widest = 0
        while (at < text.length) {
            at = minOf(text.length, at + 7)
            val made = t.made
            val next = t.apply(TestView(rows + Make.agent("3", text.take(at), true), runs = listOf(Make.run())), listOf(ViewChange(replaced = intArrayOf(2))))
            assertEquals(1, t.made - made)
            assertEquals("m:msg-3", next.growing)
            val delta = ListDelta.between(list, next.list)
            val fresh = blocks(next.list).filterIndexed { i, b -> i >= list.size || list[i] !== b }
            widest = maxOf(widest, fresh.size)
            assertTrue(delta.changed.size <= 2, "at $at: ${delta.changed}")
            assertSame(list.entries[0], next.list.entries[0])
            assertSame(list.entries[1], next.list.entries[1])
            assertEquals(blocks(timeline().apply(TestView(listOf(Make.agent("3", text.take(at), true))), all).list).drop(1).map { it.key }, blocks(next.list).drop(4).map { it.key })
            list = next.list
        }
        val end = t.apply(TestView(rows + Make.agent("3", text), runs = listOf(Make.run())), listOf(ViewChange(replaced = intArrayOf(2))))
        assertNull(end.growing)
        assertTrue(ListDelta.between(list, end.list).changed.isEmpty())
        val whole = blocks(timeline().apply(TestView(rows + Make.agent("3", text), runs = listOf(Make.run())), all).list)
        whole.zip(blocks(end.list)).forEach { (a, b) -> assertTrue(a.looksLike(b), "$a") }
        assertTrue(widest <= 3, "$widest")
    }

    @Test
    fun `a message that is written anew is drawn anew`() {
        val t = timeline()
        t.apply(TestView(listOf(Make.agent("1", "one\n\ntwo\n\nthree", true))), all)
        val b = t.apply(TestView(listOf(Make.agent("1", "one\n\nTWO", true))), listOf(ViewChange(replaced = intArrayOf(0)))).list
        assertEquals(listOf("one", "TWO"), blocks(b).filterIsInstance<TextBlock>().map { it.text.text })
        val c = t.apply(TestView(listOf(Make.agent("1", "other"))), listOf(ViewChange(replaced = intArrayOf(0)))).list
        assertEquals(listOf("other"), blocks(c).filterIsInstance<TextBlock>().map { it.text.text })
    }

    @Test
    fun `a finished message starts to grow again`() {
        val t = timeline()
        t.apply(TestView(listOf(Make.agent("1", "one"))), all)
        val b = t.apply(TestView(listOf(Make.agent("1", "one\n\n```kt\nval a", true))), listOf(ViewChange(replaced = intArrayOf(0)))).list
        assertEquals(2, b.size)
        val c = t.apply(TestView(listOf(Make.agent("1", "one\n\n```kt\nval a = 1\n```\n\nend", true))), listOf(ViewChange(replaced = intArrayOf(0)))).list
        assertEquals(3, c.size)
        assertSame(b[0], c[0])
    }

    @Test
    fun `a long fence is one item that counts its lines`() {
        val code = (1..100).joinToString("\n") { "line $it" }
        val list = timeline().apply(TestView(listOf(Make.agent("1", "a\n\n```kotlin\n$code\n```\n\nb"))), all).list
        val block = blocks(list).filterIsInstance<CodeBlock>().single()
        assertEquals(100, block.lines)
        assertEquals(code, block.code.all)
        assertEquals(18, block.head.lines().size)
        assertEquals("kotlin", block.info.label)
        val diff = blocks(timeline().apply(TestView(listOf(Make.agent("1", "```diff path=src/a.kt\n-a\n+b\n```"))), all).list)[0] as CodeBlock
        assertTrue(diff.info.isDiff)
        assertEquals("src/a.kt", diff.info.path)
    }

    @Test
    fun `the pieces of a long table agree on their columns`() {
        val table = "| a | b |\n|---|--:|\n" + (1..90).joinToString("\n") { "| $it | x |" }
        val parts = blocks(timeline().apply(TestView(listOf(Make.agent("1", table))), all).list).filterIsInstance<TableBlock>()
        assertEquals(3, parts.size)
        assertTrue(parts.all { it.sample === parts[0].rows })
        assertEquals(listOf(0f, 0f), parts.drop(1).map { it.top })
        assertEquals(listOf(true, false, false) to listOf(false, false, true), parts.map { it.ends.first } to parts.map { it.ends.last })
    }

    @Test
    fun `older rows come in above and everything else stays`() {
        val rows = (1..6).map { Make.agent("$it", "text $it") }
        val t = timeline()
        val a = t.apply(TestView(rows), all).list
        val older = (1..40).map { Make.user("o$it", "old $it") }
        val made = t.made
        val b = t.apply(TestView(older + rows), listOf(ViewChange(moved = listOf(RowsMoved(0, 0, 40))))).list
        assertEquals(40, t.made - made)
        for (i in 1 until a.entries.size) assertSame(a.entries[i], b.entries[i + 40])
        // Only its room above is another.
        assertNotSame(a.entries[0], b.entries[40])
        assertEquals(a.entries[0].blocks[0].key, b.entries[40].blocks[0].key)
        assertEquals(16f, b.entries[40].blocks[0].top)
    }

    @Test
    fun `random splices give what a fresh timeline gives`() {
        val random = Random(7)
        var id = 0
        fun row() = when (random.nextInt(4)) {
            0 -> Make.user("${id++}", "u")
            1 -> Make.agent("${id++}", "a\n\nb")
            2 -> Make.command("${id++}", "c")
            else -> Make.think("${id++}", "t")
        }
        repeat(30) {
            var rows = List(20) { row() }
            val t = timeline()
            t.apply(TestView(rows), all)
            repeat(20) {
                val changes = List(random.nextInt(1, 4)) {
                    val at = random.nextInt(rows.size + 1)
                    val removed = random.nextInt(minOf(4, rows.size - at) + 1)
                    val inserted = random.nextInt(4)
                    rows = rows.take(at) + List(inserted) { row() } + rows.drop(at + removed)
                    val replaced = if (rows.isEmpty()) IntArray(0) else intArrayOf(random.nextInt(rows.size))
                    rows = rows.mapIndexed { i, r -> if (i in replaced) row() else r }
                    ViewChange(moved = listOf(RowsMoved(at, removed, inserted)), replaced = replaced)
                }
                val kept = t.apply(TestView(rows), changes).list
                val anew = timeline().apply(TestView(rows), all).list
                assertEquals(blocks(anew).map { it.key to it.top }, blocks(kept).map { it.key to it.top })
            }
        }
    }

    @Test
    fun `a source that says too little is not believed over its rows`() {
        val t = timeline()
        t.apply(TestView(listOf(Make.user("1", "a"), Make.agent("2", "b"))), all)
        val rows = listOf(Make.user("1", "a"), Make.agent("2", "b"), Make.agent("3", "c"))
        assertEquals(3, t.apply(TestView(rows), listOf(ViewChange())).list.entries.size)
        assertEquals(1, t.apply(TestView(rows.take(1)), listOf(ViewChange())).list.entries.size)
    }

    @Test
    fun `the same id twice does not make the same key twice`() {
        val rows = listOf(Make.agent("1", "a"), Make.agent("1", "b"), Make.command("1", "x"), Make.user("2", "c"), Make.command("1", "x"))
        val keys = blocks(timeline().apply(TestView(rows), all).list).map { it.key }
        assertEquals(keys.size, keys.toSet().size)
    }

    @Test
    fun `an approval leaves a line when it is decided`() {
        val row = Make.row(Make.item("approval_request", "1", "requestId" to "r", "requestKind" to "command", "prompt" to "pnpm test", "status" to "waiting"))
        val t = timeline()
        assertEquals(0, t.apply(TestView(listOf(row), requests = listOf(Make.request("r", "pending"))), all).list.size)
        val allowed = t.apply(TestView(listOf(row), requests = listOf(Make.request("r", "resolved", "accept"))), listOf(ViewChange(requests = true))).list
        assertEquals("Allowed pnpm test" to NoteMark.Check, (allowed[0] as NoteBlock).let { it.text.text to it.mark })
        val denied = timeline().apply(TestView(listOf(row), requests = listOf(Make.request("r", "resolved", "decline"))), all).list
        assertEquals("Denied pnpm test" to NoteMark.No, (denied[0] as NoteBlock).let { it.text.text to it.mark })
    }

    @Test
    fun `answers stand with their questions`() {
        val questions = listOf(mapOf("id" to "q1", "question" to "Which?"), mapOf("id" to "q2", "question" to "When?"))
        val row = Make.row(Make.item("user_input_request", "1", "requestId" to "r", "questions" to questions, "status" to "waiting"))
        val answers = mapOf("q1" to listOf("A", "B"), "q2" to mapOf("answers" to listOf("Now")))
        val list = timeline().apply(TestView(listOf(row), requests = listOf(Make.request("r", "resolved", answers = answers))), all).list
        assertEquals(listOf("Which?" to "A, B", "When?" to "Now"), (list[0] as AnswersBlock).all.map { it.question to it.text })
    }

    @Test
    fun `queued messages are chips and no rows`() {
        val rows = listOf(Make.agent("1", "a", true), Make.user("2", "then this", "inputIntent" to "queued_turn", "status" to "pending"))
        val runs = listOf(Make.run(), Make.run("run-2", "queued", "userMessageId" to "msg-2", "queuePosition" to 0))
        val r = timeline().apply(TestView(rows, runs = runs, messages = listOf(Make.message("msg-2", "then\nthis"))), all)
        assertEquals(1, r.list.entries.size)
        assertEquals(listOf(Queued("msg-2", "then this", "then\nthis")), r.queue)
        assertEquals(StepLine("Writing the reply"), r.run!!.line)
    }

    @Test
    fun `shell wrappers are not part of a command`() {
        assertEquals("pnpm test", commandText("/bin/bash -lc 'pnpm test'"))
        assertEquals("a b", commandText("zsh -c \"a\n  b\""))
        assertEquals("bash run.sh", commandText("bash run.sh"))
        assertEquals(200, commandText("x".repeat(5000)).length)
    }

    private companion object {
        val STREAMED = "The queue is **one** long list, so `a()` blocks.\n\n### What changes\n\n1. Each one\n2. A lane\n   more\n\n- [ ] task\n\n" +
            "```kotlin\n" + (1..60).joinToString("\n") { "val x$it = \"$it\" // c" } + "\n```\n\n| a | b |\n|---|---|\n| 1 | 2 |\n| 3 | `4` |\n\n> quoted\n> more\n\nThe [end](https://example.invalid)."
    }
}
