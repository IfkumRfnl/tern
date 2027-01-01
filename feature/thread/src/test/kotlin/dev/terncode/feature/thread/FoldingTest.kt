package dev.terncode.feature.thread

import dev.terncode.feature.thread.fake.Make
import dev.terncode.feature.thread.model.ActsBlock
import dev.terncode.feature.thread.model.EntryKind
import dev.terncode.feature.thread.model.EntryMaker
import dev.terncode.feature.thread.model.FoldBlock
import dev.terncode.feature.thread.model.LongText
import dev.terncode.feature.thread.model.MoreBlock
import dev.terncode.feature.thread.model.NoteBlock
import dev.terncode.feature.thread.model.Shown
import dev.terncode.feature.thread.model.StepKind
import dev.terncode.feature.thread.model.TailCodec
import dev.terncode.feature.thread.model.TextBlock
import dev.terncode.feature.thread.model.stepOf
import dev.terncode.feature.thread.view.ViewChange
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A settled run behind one line, as T3 folds it; the user's long messages folded too. */
class FoldingTest {
    private val all = listOf(ViewChange.EVERYTHING)

    private val turn = listOf(Make.user("1", "Go"), Make.agent("2", "Looking first."), Make.command("3", "ls"), Make.command("4", "cat a"), Make.agent("5", "All done."))

    private fun over(vararg more: Pair<String, Any?>) = Make.run("run-1", "completed", "completedAt" to "2026-06-20T10:00:46.000Z", *more)

    private fun kinds(view: TestView) = timeline(folds = true).apply(view, all).list.entries.map { it.kind }

    @Test
    fun `a run that is over shows its last reply under one line of how long it worked`() {
        val list = timeline(folds = true).apply(TestView(turn, runs = listOf(over())), all).list
        assertEquals(listOf(EntryKind.User, EntryKind.Fold, EntryKind.Prose), list.entries.map { it.kind })
        val fold = list.entries[1].blocks.single() as FoldBlock
        assertEquals("Worked for 46s", fold.label)
        assertEquals(2, fold.work.steps)
        assertFalse(fold.open)
        assertEquals("m:msg-5", list.entries[2].key)
        assertEquals(listOf("m:msg-2", "w:3"), list.entries[1].inner.map { it.key })
    }

    @Test
    fun `what goes on, failed, or was stopped last is shown whole`() {
        val whole = listOf(EntryKind.User, EntryKind.Prose, EntryKind.Work, EntryKind.Prose)
        assertEquals(whole, kinds(TestView(turn, runs = listOf(Make.run("run-1", "failed")))))
        assertEquals(whole, kinds(TestView(turn, runs = listOf(Make.run("run-1", "interrupted")))))
        assertEquals(whole, kinds(TestView(turn.dropLast(1) + Make.agent("5", "All do", streaming = true))))
    }

    @Test
    fun `a stopped run folds once a newer one has begun`() {
        val rows = turn + Make.user("6", "Again")
        val runs = listOf(Make.run("run-1", "interrupted", "ordinal" to 1, "completedAt" to "2026-06-20T10:02:00.000Z"), Make.run("run-2", "running", "ordinal" to 2))
        val list = timeline(folds = true).apply(TestView(rows, runs = runs), all).list
        assertEquals("You stopped after 2m 00s", (list.entries[1].blocks.single() as FoldBlock).label)
    }

    @Test
    fun `a run parted by a message that is not its own steer folds twice under keys of their own`() {
        // Seen on the phone: a message of another run, or one whose run is not known, in the middle of a run made two "f:run-1".
        val rows = turn + Make.user("6", "More", "runId" to "run-2") + Make.command("7", "ls") + Make.agent("8", "Done again.")
        for (runs in listOf(listOf(over()), emptyList())) {
            val keys = timeline(folds = true).apply(TestView(rows, runs = runs), all).list.entries.map { it.key }
            assertEquals(keys.toSet().size, keys.size, keys.toString())
            assertEquals(2, keys.count { it.startsWith("f:run-1") })
        }
    }

    @Test
    fun `what two runs at once did is in the list once, with the folds of both open`() {
        // The list ends the app when two items have one key.
        val other = "runId" to "run-2"
        fun reply(id: String, text: String) = Make.row(Make.item("assistant_message", id, "messageId" to "msg-$id", "text" to text, other))
        val rows = listOf(
            Make.user("1", "Go"), Make.agent("2", "Looking first."), reply("4", "Me too."),
            Make.command("5", "ls"), Make.command("6", "cat a", other), Make.agent("7", "All done."), reply("8", "Done too."),
        )
        val list = timeline(folds = true).apply(TestView(rows, runs = listOf(over(), Make.run("run-2", "completed", "ordinal" to 2, "completedAt" to "2026-06-20T10:01:46.000Z"))), all).list
        val folds = list.entries.filter { it.kind == EntryKind.Fold }
        assertTrue(folds[0].inner.any { it in folds[1].inner }, "they overlap")
        val shown = Shown()
        folds.forEach { shown.toggleFold(it.key) }
        val keys = shown.of(list).entries.map { it.key }
        assertEquals(keys.distinct(), keys)
        assertTrue(keys.containsAll(folds.flatMap { f -> f.inner.map { it.key } }), "and nothing is left out")
    }

    @Test
    fun `a run with nothing but its reply has no fold`() {
        assertEquals(listOf(EntryKind.User, EntryKind.Prose), kinds(TestView(listOf(Make.user("1", "Hi"), Make.agent("2", "Hello")), runs = listOf(over()))))
    }

    @Test
    fun `what the provider blocked and what ended the run stay in sight`() {
        val notice = Make.row(Make.item("system_notice", "3a", "level" to "warning", "message" to "Claude Code blocked `Bash`"))
        val list = timeline(folds = true).apply(TestView(turn.take(3) + notice + turn.drop(3), runs = listOf(over())), all).list
        val note = list.entries.flatMap { it.blocks }.filterIsInstance<NoteBlock>().single()
        assertEquals("Claude Code blocked Bash", note.words)
        assertEquals(listOf(EntryKind.User, EntryKind.Fold, EntryKind.Note, EntryKind.Prose), list.entries.map { it.kind })
    }

    @Test
    fun `without the times of the run, it is from the prompt to the end of the last`() {
        val list = timeline(folds = true).apply(TestView(turn), all).list
        assertEquals("Worked for 2s", (list.entries[1].blocks.single() as FoldBlock).label)
    }

    @Test
    fun `while a card says that a limit ended the run, its own notice of that is left out`() {
        val limit = Make.row(Make.item("error", "6", "status" to "failed", "failure" to mapOf("class" to "usage_limit", "message" to "Try again later.")))
        val list = timeline(folds = true).apply(TestView(turn + limit, runs = listOf(Make.run("run-1", "failed"))), all).list
        val shown = Shown()
        assertEquals(EntryKind.Note, shown.of(list).entries.last().kind)
        assertTrue(shown.setLimited("run-1"))
        assertEquals(EntryKind.Prose, shown.of(list).entries.last().kind)
        assertTrue(shown.setLimited("run-2"))
        assertEquals(EntryKind.Note, shown.of(list).entries.last().kind)
    }

    @Test
    fun `opened, it shows what it hides in its place, and its work opens too`() {
        val list = timeline(folds = true).apply(TestView(turn, runs = listOf(over())), all).list
        val shown = Shown()
        assertSame(list, shown.of(list))
        assertTrue(shown.toggleFold(list.entries[1].key))
        val open = shown.of(list)
        assertEquals(listOf("m:msg-1", "f:run-1", "m:msg-2", "w:3", "m:msg-5"), open.entries.map { it.key })
        assertTrue((open.entries[1].blocks.single() as FoldBlock).open)
        val work = shown.sourceOf(list, "w:3")!!
        assertTrue(shown.toggleGroup(work))
        assertEquals(1 + 2, shown.of(list).entries[3].blocks.size)
        assertFalse(shown.toggleFold(list.entries[1].key))
        assertEquals(list.entries.map { it.key }, shown.of(list).entries.map { it.key })
    }

    @Test
    fun `an agent it started does not count as time it worked`() {
        val agent = stepOf(Make.item("subagent", "a", "subagentId" to "s1", "prompt" to "Build it", "completedAt" to "2026-06-20T10:31:42.000Z"))!!
        val command = stepOf(Make.command("c", "ls").item)!!
        assertEquals(StepKind.Agent, agent.kind)
        assertEquals(2_000, EntryMaker.summary(listOf(agent, command), null).ms)
    }

    @Test
    fun `the fold is kept with the tail and its line taken over`() {
        val view = TestView(turn, runs = listOf(over()))
        val tail = TailCodec.decode(TailCodec.encode(timeline(folds = true).apply(view, all).list, 1))!!
        assertEquals(EntryKind.Fold, tail.entries[1].kind)
        val t = timeline(folds = true)
        t.startFrom(tail)
        val list = t.apply(view, all).list
        assertSame(tail.entries[1].blocks[0], list.entries[1].blocks[0])
        assertEquals(2, list.entries[1].inner.size)
    }

    @Test
    fun `a long message of the user shows its beginning, and all of it when asked`() {
        val long = (1..30).joinToString("\n") { "Line $it of what I want done today." }
        val list = timeline().apply(TestView(listOf(Make.user("1", long), Make.agent("2", "Ok"))), all).list
        val user = list.entries[0]
        val more = user.blocks.filterIsInstance<MoreBlock>().single()
        assertFalse(more.open)
        assertTrue(more.card.last)
        val shownText = user.blocks.filterIsInstance<TextBlock>().joinToString("\n") { it.text.text }
        assertTrue(shownText.endsWith("…") && shownText.length < long.length / 2, shownText)
        assertTrue(user.blocks.last() is ActsBlock)
        val shown = Shown()
        shown.toggleWhole(user.key)
        val whole = shown.of(list).entries[0]
        assertTrue(whole.blocks.filterIsInstance<MoreBlock>().single().open)
        assertTrue(whole.blocks.filterIsInstance<TextBlock>().joinToString("\n") { it.text.text }.contains("Line 30"))
        assertEquals(user.blocks[0].top, whole.blocks[0].top)
        assertTrue(whole.blocks.last() is ActsBlock)
        assertFalse(LongText.isLong("Short and sweet."))
    }

    @Test
    fun `quotes count as their chips, and the fold never cuts into one`() {
        val quote = "[Assistant quote](t3-citation://v1/env/thread/msg?text=" + "word+".repeat(60) + "&start=0&end=300)"
        assertFalse(LongText.isLong("$quote\n\n$quote\n\nand rebuild the pull request too while going"))
        val long = (1..20).joinToString(" ") { "$quote then a few words more" }
        assertTrue(LongText.isLong(long))
        val shown = LongText.beginning(long)
        val whole = Regex("""\[Assistant quote]\([^)]*\)""").findAll(shown).count()
        assertTrue(whole > 0, shown)
        assertEquals(whole, shown.split("[Assistant quote](").size - 1, shown)
    }
}
