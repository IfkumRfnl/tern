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
import dev.terncode.feature.thread.model.diffCounts
import dev.terncode.feature.thread.model.diffLines
import dev.terncode.feature.thread.model.elapsed
import dev.terncode.feature.thread.view.Outgoing
import dev.terncode.feature.thread.view.RowsMoved
import dev.terncode.feature.thread.view.SendLine
import dev.terncode.feature.thread.view.StoredTail
import dev.terncode.feature.thread.view.ViewChange
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random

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

    @Test
    fun `a sent message keeps its place when the thread has it`() {
        val list = worked()
        val shown = Shown()
        shown.setOutgoing(listOf(Outgoing("msg-9", "Next **one**", line = SendLine("Sending"))))
        val sending = shown.of(list)
        assertEquals(listOf(EntryKind.User, EntryKind.Status), sending.entries.takeLast(2).map { it.kind })
        // After a start the message is there before the thread is.
        val early = Shown()
        early.setOutgoing(listOf(Outgoing("msg-9", "Next **one**", line = SendLine("Sending"))))
        early.of(RenderList(emptyList()))
        assertTrue(early.of(list).entries.let { it[it.size - 2] }.blocks[0].looksLike(sending.entries[sending.entries.size - 2].blocks[0]))
        val t = timeline()
        val rows = listOf(Make.user("1", "a"), Make.command("2", "x"), Make.command("3", "y"), Make.agent("4", "b"), Make.user("9", "Next **one**"))
        val arrived = t.apply(TestView(rows), all).list
        shown.setOutgoing(listOf(Outgoing("msg-9", "Next **one**", line = SendLine("Sent"))))
        val sent = shown.of(arrived)
        assertTrue(sent.entries[sent.entries.size - 2].blocks[0].looksLike(sending.entries[sending.entries.size - 2].blocks[0]))
        assertTrue(ListDelta.between(sending, sent).changed.any { it is StatusBlock })
        // What is composed holds the list of before, and must not put its line back.
        val at = (0 until sending.size).first { sending[it] is StatusBlock }
        assertTrue(sent.newest(at, sending[at]) === sent[at])
        assertTrue(sent.newest(at + 50, sending[at]) === sending[at] && sent.newest(0, sending[at]) === sending[at])
        assertEquals(sending.entries.last().key, sent.entries.last().key)
        shown.setOutgoing(emptyList())
        assertEquals(arrived.entries, shown.of(arrived).entries)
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
