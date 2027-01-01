package dev.terncode.feature.thread

import dev.terncode.feature.thread.fake.Make
import dev.terncode.feature.thread.model.BarRule
import dev.terncode.feature.thread.model.BlockKey
import dev.terncode.feature.thread.model.CodeWrap
import dev.terncode.feature.thread.model.DetailBlock
import dev.terncode.feature.thread.model.DiffKind
import dev.terncode.feature.thread.model.Entry
import dev.terncode.feature.thread.model.EntryKind
import dev.terncode.feature.thread.model.Follow
import dev.terncode.feature.thread.model.Glide
import dev.terncode.feature.thread.model.ListDelta
import dev.terncode.feature.thread.model.Nest
import dev.terncode.feature.thread.model.RText
import dev.terncode.feature.thread.model.RenderList
import dev.terncode.feature.thread.model.Shown
import dev.terncode.feature.thread.model.StatusBlock
import dev.terncode.feature.thread.model.StepBlock
import dev.terncode.feature.thread.model.TailCodec
import dev.terncode.feature.thread.model.TextBlock
import dev.terncode.feature.thread.model.TextRole
import dev.terncode.feature.thread.model.WorkBlock
import dev.terncode.feature.thread.model.diffCounts
import dev.terncode.feature.thread.model.diffLines
import dev.terncode.feature.thread.model.elapsed
import dev.terncode.feature.thread.view.Outgoing
import dev.terncode.feature.thread.view.RowsMoved
import dev.terncode.feature.thread.view.SendLine
import dev.terncode.feature.thread.view.SendMark
import dev.terncode.feature.thread.view.SendTone
import dev.terncode.feature.thread.view.StoredTail
import dev.terncode.feature.thread.view.ViewChange
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RulesTest {
    private val all = listOf(ViewChange.EVERYTHING)

    // Follow

    @Test
    fun `following stops the moment a finger is down and goes on when it lifts without a move`() {
        val f = Follow()
        assertTrue(f.follows)
        f.fingerDown()
        assertFalse(f.follows)
        f.fingerUp()
        assertTrue(f.follows)
    }

    @Test
    fun `following stops when the list moves up and resumes only at the very end`() {
        val f = Follow()
        f.fingerDown()
        f.moved(-1f, 1f)
        f.fingerUp()
        assertFalse(f.follows)
        f.moved(30f, 200f)
        assertFalse(f.follows)
        f.moved(5f, 39f)
        assertTrue(f.follows)
        // A fling upwards that the edge throws back is at the end again only when it touches it.
        f.moved(-2f, 39f)
        assertFalse(f.follows)
        f.moved(-0.5f, 3f)
        assertTrue(f.follows)
        f.fingerDown()
        f.moved(-0.5f, 3f)
        assertFalse(f.sticks)
    }

    @Test
    fun `what is missed is counted and forgotten at the end`() {
        val f = Follow()
        f.grew(2)
        assertEquals(0, f.missed)
        f.moved(-50f, 900f)
        f.grew(1)
        f.grew(2)
        assertEquals(3, f.missed)
        assertTrue(f.offersJump(900f))
        assertFalse(f.offersJump(10f))
        f.toEnd()
        assertEquals(0, f.missed)
        assertFalse(f.offersJump(900f))
    }

    @Test
    fun `the bar goes on the way down and comes back on the way up, near the start and at the end`() {
        val b = BarRule()
        assertFalse(b.moved(5f, 300f, 900f))
        assertTrue(b.moved(5f, 305f, 895f))
        assertTrue(b.hidden)
        assertFalse(b.moved(-3f, 302f, 900f))
        assertTrue(b.moved(-4f, 298f, 900f))
        assertFalse(b.hidden)
        b.moved(40f, 400f, 500f)
        assertTrue(b.hidden)
        b.moved(1f, 401f, 20f)
        assertFalse(b.hidden)
        b.moved(40f, 400f, 500f)
        b.moved(-1f, 60f, 500f)
        assertFalse(b.hidden)
    }

    // Diff and code

    @Test
    fun `a patch has the numbers and the words of the prototype`() {
        val lines = diffLines("--- a/x\n+++ b/x\n@@ -41,4 +41,5 @@ class SyncWorker\n     run {\n-        val ops = queue.all()\n-        gone()\n+        val ops = queue.lanes()\n     }")
        assertEquals(listOf(DiffKind.Hunk, DiffKind.Same, DiffKind.Removed, DiffKind.Removed, DiffKind.Added, DiffKind.Same), lines.map { it.kind })
        assertEquals(listOf(0, 41, 42, 43, 42, 43), lines.map { it.number })
        assertEquals("class SyncWorker", lines[0].text)
        assertEquals("all", lines[2].text.substring(lines[2].from, lines[2].to))
        assertEquals("lanes", lines[4].text.substring(lines[4].from, lines[4].to))
        assertEquals(0, lines[3].to)
        assertEquals(2 to 1, diffCounts("--- a\n+++ b\n+1\n+2\n-3\n 4"))
        // Lines of SQL and of C that look like the head of a file, and a second file.
        val sql = "--- a/q.sql\n+++ b/q.sql\n@@ -1,4 +1,3 @@\n select 1;\n--- a/comment\n--- drop it\n+++ b/added\n select 2;\n--- a/x\n+++ b/x\n@@ -1 +1 @@\n-1\n+2"
        assertEquals(listOf("-- a/comment", "-- drop it", "1"), diffLines(sql).filter { it.kind == DiffKind.Removed }.map { it.text })
        assertEquals(listOf("++ b/added", "2"), diffLines(sql).filter { it.kind == DiffKind.Added }.map { it.text })
        assertEquals(2 to 3, diffCounts(sql))
    }

    @Test
    fun `a patch of anything at all is read to its end`() {
        val random = Random(3)
        repeat(300) {
            val source = List(random.nextInt(30)) { listOf("+", "-", " ", "@@ -1 +1 @@", "", "+++ b", "--- a", "x").random(random) + listOf("", "a b", "é 😀").random(random) }.joinToString("\n")
            for (l in diffLines(source)) assertTrue(l.from >= 0 && l.to >= l.from && l.to <= l.text.length, source)
        }
    }

    @Test
    fun `wrapped code loses nothing and breaks after spaces`() {
        val text = "fun main() { println(\"a long line\") }"
        assertEquals(listOf("fun main() { ", "println(\"a ", "long line\") ", "}"), pieces(text, 12))
        assertEquals(listOf("abcde", "fghij", "k"), pieces("abcdefghijk", 5))
        val random = Random(5)
        repeat(500) {
            val s = CharArray(random.nextInt(60)) { if (random.nextInt(4) == 0) ' ' else 'x' }.concatToString()
            val columns = random.nextInt(1, 20)
            val parts = pieces(s, columns)
            assertEquals(s, parts.joinToString(""))
            assertTrue(parts.all { it.trimEnd().length <= columns }, "$s at $columns: $parts")
        }
        assertEquals(3, CodeWrap.count("ab\n\nc", 5))
        assertEquals("a b", CodeWrap.withoutTabs("a\tb"))
        assertTrue(CodeWrap.isCells("fun a() {}\n"))
        assertFalse(CodeWrap.isCells("é"))
    }

    private fun pieces(s: String, columns: Int): List<String> {
        val starts = CodeWrap.starts(s, 0, s.length, columns)
        return starts.indices.map { s.substring(starts[it], starts.getOrElse(it + 1) { s.length }) }
    }

    @Test
    fun `times read as in the prototype`() {
        assertEquals(listOf("0s", "41s", "2m 05s", "1h 07m"), listOf(-5L, 41_000L, 125_000L, 4_020_000L).map { elapsed(it) })
    }

    // What the phone adds

    private fun worked() = timeline().apply(TestView(listOf(Make.user("1", "a"), Make.command("2", "x"), Make.command("3", "y"), Make.agent("4", "b"))), all).list

    @Test
    fun `work opens in its place and nothing around it changes`() {
        val list = worked()
        val shown = Shown()
        val closed = shown.of(list)
        assertEquals(list.entries, closed.entries)
        assertTrue(shown.toggleGroup(list.entries[1]))
        val open = shown.of(list)
        assertEquals(closed.size + 2, open.size)
        assertSame(list.entries[0], open.entries[0])
        assertSame(list.entries[3 - 1], open.entries[2])
        shown.toggleStep("3")
        val detail = shown.of(list)
        assertTrue(detail.entries[1].blocks.last() is DetailBlock)
        assertSame(open.entries[1].blocks[1], detail.entries[1].blocks[1])
        assertEquals(listOf(true, false), detail.entries[1].blocks.filterIsInstance<StepBlock>().map { it.card.first })
        shown.toggleGroup(list.entries[1])
        assertEquals(list.entries, shown.of(list).entries)
    }

    @Test
    fun `the line of a step that is alone opens what is behind the step`() {
        val list = timeline().apply(TestView(listOf(Make.command("1", "x"), Make.agent("2", "a"))), all).list
        val shown = Shown()
        shown.toggleGroup(list.entries[0])
        assertEquals(listOf("WorkBlock", "DetailBlock"), shown.of(list).entries[0].blocks.map { it::class.simpleName })
    }

    @Test
    fun `open work leaves the other groups as they are`() {
        val list = timeline().apply(TestView(listOf(Make.command("1", "x"), Make.agent("2", "a"), Make.command("3", "y"), Make.agent("4", "b"))), all).list
        val shown = Shown()
        shown.toggleGroup(list.entries[0])
        val open = shown.of(list)
        assertSame(list.entries[2], open.entries[2])
        assertSame(open.entries[0], shown.of(list).entries[0])
    }

    @Test
    fun `an open group stays open when older work joins it`() {
        val t = timeline()
        val rows = listOf(Make.command("2", "x"), Make.agent("3", "b"))
        val shown = Shown()
        shown.toggleGroup(t.apply(TestView(rows), all).list.entries[0])
        val more = t.apply(TestView(listOf(Make.command("1", "w")) + rows), listOf(ViewChange(moved = listOf(RowsMoved(0, 0, 1))))).list
        assertEquals(listOf("1", "2"), shown.of(more).entries[0].blocks.filterIsInstance<StepBlock>().map { it.step.id })
    }

    private fun sending(mark: SendMark? = null, tone: SendTone = SendTone.Quiet, queues: Boolean = false) = listOf(Outgoing("msg-9", "Next **one**", line = SendLine("x", tone, mark), queues = queues))

    private fun arrived() = timeline().apply(
        TestView(listOf(Make.user("1", "a"), Make.command("2", "x"), Make.command("3", "y"), Make.agent("4", "b"), Make.user("9", "Next **one**"))), all,
    ).list

    @Test
    fun `a message is there from the tap on, and the thread's own takes its place without a change`() {
        val list = worked()
        val shown = Shown()
        shown.setOutgoing(sending(), at = 1_000)
        val first = shown.of(list, now = 1_000)
        assertEquals(EntryKind.User, first.entries.last().kind)
        assertTrue(shown.isSending)
        // Done with in the outbox, and not in the thread yet: it stays as it is.
        shown.setOutgoing(sending(SendMark.Sent), at = 1_100)
        assertSame(first.entries.last(), shown.of(list, now = 1_100).entries.last())
        shown.setOutgoing(emptyList(), at = 1_200)
        assertSame(first.entries.last(), shown.of(list, now = 1_200).entries.last())
        assertTrue(shown.isSending)
        val arrived = arrived()
        val after = shown.of(arrived, now = 1_300)
        assertEquals(arrived.entries, after.entries)
        assertEquals(first.entries.last().blocks.map { it.key }, after.entries.last().blocks.map { it.key })
        assertTrue(ListDelta.between(first, after).sameItems)
        assertTrue(first.entries.last().blocks[0].looksLike(after.entries.last().blocks[0]))
        // After a start the message is there before the thread is.
        val early = Shown()
        early.setOutgoing(sending(), at = 1_000)
        early.of(RenderList(emptyList()))
        assertTrue(early.of(list, now = 1_000).entries.last().blocks[0].looksLike(first.entries.last().blocks[0]))
    }

    @Test
    fun `a message that the thread never shows is not held for ever, and one that went wrong goes when it is taken back`() {
        val shown = Shown()
        shown.setOutgoing(sending(), at = 1_000)
        shown.setOutgoing(emptyList(), at = 2_000)
        assertTrue(!shown.settle(emptySet(), before = 1_500) && shown.isOwn("m:msg-9"))
        assertTrue(shown.settle(emptySet(), before = 2_500))
        assertEquals(worked().entries.size, shown.of(worked()).entries.size)
        shown.setOutgoing(sending(SendMark.Failed, SendTone.Bad), at = 3_000)
        assertEquals(listOf(EntryKind.User, EntryKind.Status), shown.of(worked(), now = 3_000).entries.takeLast(2).map { it.kind })
        shown.setOutgoing(emptyList(), at = 3_100)
        assertEquals(worked().entries.size, shown.of(worked()).entries.size)
    }

    @Test
    fun `it says that it is being sent only when that takes long`() {
        val shown = Shown()
        shown.setOutgoing(sending(), at = 1_000)
        assertEquals(EntryKind.User, shown.of(worked(), now = 1_000 + Shown.SLOW_MILLIS - 1).entries.last().kind)
        assertEquals(EntryKind.Status, shown.of(worked(), now = 1_000 + Shown.SLOW_MILLIS).entries.last().kind)
        // What is composed holds the list of before, and must not put its line back.
        val before = shown.of(worked(), now = 9_000)
        shown.setOutgoing(sending(tone = SendTone.Warning), at = 9_000)
        val next = shown.of(worked(), now = 9_000)
        val at = (0 until before.size).first { before[it] is StatusBlock }
        assertTrue(next.newest(at, before[at]) === next[at] && next[at] !== before[at])
        assertTrue(next.newest(at + 50, before[at]) === before[at] && next.newest(0, before[at]) === before[at])
    }

    @Test
    fun `what goes on is said below a message that was just sent, and the work above it is over`() {
        val list = timeline().apply(TestView(listOf(Make.user("1", "a"), Make.command("2", "x", "status" to "running")), runs = listOf(Make.run(status = "running"))), all).list
        fun running(l: RenderList) = l.entries.mapNotNull { (it.blocks.firstOrNull() as? WorkBlock)?.work?.running }
        val shown = Shown()
        val said = running(shown.of(list)).single()
        assertNull(shown.workAbove)
        shown.setOutgoing(sending(), at = 1_000)
        val sent = shown.of(list, now = 1_000)
        assertEquals(said, shown.workAbove)
        assertTrue(running(sent).isEmpty())
        assertSame(sent.entries[1], shown.of(list, now = 1_001).entries[1])
        // One that waits above the composer changes nothing in the thread.
        shown.setOutgoing(emptyList(), at = 1_100)
        shown.settle(setOf("msg-9"), before = 0)
        shown.setOutgoing(sending(queues = true), at = 1_200)
        assertEquals(listOf(said), running(shown.of(list, now = 1_200)))
        assertNull(shown.workAbove)
    }

    @Test
    fun `a message that waits for the run goes to the others that do`() {
        val shown = Shown()
        shown.setOutgoing(sending(queues = true))
        assertEquals(worked().entries.size, shown.of(worked()).entries.size)
        assertEquals(listOf("msg-9"), shown.queueing.map { it.id })
        assertTrue(!shown.isSending)
        shown.setOutgoing(emptyList())
        shown.settle(setOf("msg-9"), before = 0)
        shown.of(worked())
        assertTrue(shown.queueing.isEmpty())
    }

    @Test
    fun `a glide closes without going past, and keeps its speed when more is added`() {
        val g = Glide(17f)
        g.add(300f)
        var last = g.left
        repeat(6) {
            g.step(1 / 120f)
            assertTrue(g.left < last && g.left > 0f)
            last = g.left
        }
        val step = last.also { g.step(1 / 120f) } - g.left
        g.add(100f)
        val at = g.left
        g.step(1 / 120f)
        assertTrue(at - g.left > step)
        var frames = 0
        while (!g.isOver && frames < 200) {
            g.step(1 / 120f)
            assertTrue(g.left >= 0f)
            frames++
        }
        assertTrue(frames in 20..70, "$frames frames")
        g.add(900f, most = 400f)
        assertEquals(400f, g.left)
    }

    // The tail

    private fun rich(): RenderList {
        val md = "Text **b** *i* `c` ~~s~~ [l](https://example.invalid \"t\")\n\n# H\n\n- a\n  > q\n\n1. n\n\n- [x] t\n\n```kt\nval a\n```\n\n| a | b |\n|:-:|--:|\n| 1 | `2` |\n\n" +
            (1..90).joinToString("\n", "| x |\n|---|\n") { "| $it |" } + "\n\n![p](a.png)\n\n---\n\n<b>html</b>"
        val rows = listOf(
            Make.user("1", "Look at **this**", "attachments" to listOf(mapOf("id" to "a", "type" to "image", "name" to "p.png"))),
            Make.command("2", "x"), Make.agent("3", md), Make.row(Make.item("system_notice", "4", "message" to "careful", "level" to "warning")),
            Make.row(Make.item("telepathy", "5")), Make.row(Make.item("proposed_plan", "6", "planId" to "p", "markdown" to "Do it")),
            Make.row(Make.item("dynamic_tool", "7", "toolName" to "x", "toolSource" to mapOf("key" to "mcp:Linear", "name" to "Linear", "kind" to "integration"))),
            Make.row(Make.item("handoff", "8", "contextHandoffId" to "h", "fromProviderInstanceIds" to listOf("codex"), "toProviderInstanceId" to "claude", "toModel" to "opus")),
        )
        return timeline().apply(TestView(rows), all).list
    }

    @Test
    fun `a tail comes back as it was`() {
        val list = rich()
        val tail = TailCodec.encode(list, 42)
        assertEquals(42, tail.sequence)
        val back = TailCodec.decode(tail)!!
        assertEquals(list.entries.map { it.key to it.kind }, back.entries.map { it.key to it.kind })
        for (i in 0 until list.size) assertTrue(list[i].looksLike(back[i]), "${list[i]}")
        assertEquals(list.entries.map { it.text?.text }, back.entries.map { it.text?.text })
        assertTrue(ListDelta.between(back, list).sameItems)
    }

    @Test
    fun `a tail is the last forty and small`() {
        val rows = (1..300).map { Make.agent("$it", "text $it " + "word ".repeat(4000)) }
        val tail = TailCodec.encode(timeline().apply(TestView(rows), all).list, 1)
        val back = TailCodec.decode(tail)!!
        assertEquals("m:msg-300", back.entries.last().key)
        assertTrue(back.entries.size in 4..12, "${back.entries.size}")
        assertEquals(40, TailCodec.decode(TailCodec.encode(timeline().apply(TestView((1..300).map { Make.agent("$it", "short") }), all).list, 1))!!.entries.size)
        assertTrue(tail.payload.size <= TailCodec.BYTES + 8192)
        val open = Shown().also { it.toggleGroup(worked().entries[1]) }.of(worked())
        assertTrue(TailCodec.decode(TailCodec.encode(open, 1))!!.entries.all { e -> e.blocks.none { it is StepBlock } })
    }

    @Test
    fun `a tail whose runs do not fit their text is none`() {
        fun read(runs: IntArray): RenderList? {
            val block = TextBlock(BlockKey("k", 0), 0f, TextRole.Body, RText("ab", runs, emptyArray()), Nest.NONE)
            return TailCodec.decode(TailCodec.encode(RenderList(listOf(Entry("k", EntryKind.Prose, listOf(block)))), 1))
        }
        assertNotNull(read(intArrayOf(2, 0, -1)))
        for (bad in listOf(intArrayOf(5, 0, -1), intArrayOf(2, 0, 0), intArrayOf(1, 0, -1), intArrayOf(2, 0, -1, 1, 0, -1, 2, 0, -1), intArrayOf(2, 0))) assertNull(read(bad))
    }

    @Test
    fun `a tail of another version or a damaged one is none`() {
        val tail = TailCodec.encode(rich(), 1)
        assertNull(TailCodec.decode(StoredTail(1, TailCodec.VERSION + 1, tail.payload, null)))
        val random = Random(11)
        var read = 0
        for (i in tail.payload.indices step 3) {
            val bad = tail.payload.clone()
            bad[i] = random.nextInt().toByte()
            // It may be read, but it must not throw, and what is read can be drawn.
            TailCodec.decode(StoredTail(1, TailCodec.VERSION, bad, null))?.let { list -> read++; for (k in 0 until list.size) list[k].toString() }
        }
        for (n in 0 until tail.payload.size step 97) assertNull(TailCodec.decode(StoredTail(1, TailCodec.VERSION, tail.payload.copyOf(n), null))?.takeIf { it.size == rich().size })
        assertNotNull(read)
    }
}
