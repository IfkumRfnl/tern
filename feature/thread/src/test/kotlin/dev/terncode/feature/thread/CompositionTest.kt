package dev.terncode.feature.thread

import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import dev.terncode.design.overlay.rememberOverlays
import dev.terncode.design.tokens.DarkTheme
import dev.terncode.feature.thread.fake.FakeLoad
import dev.terncode.feature.thread.fake.FakeTails
import dev.terncode.feature.thread.fake.FakeThreadSource
import dev.terncode.feature.thread.fake.FakeThreads
import dev.terncode.feature.thread.fake.FakeView
import dev.terncode.feature.thread.fake.Make
import dev.terncode.feature.thread.model.ActsBlock
import dev.terncode.feature.thread.model.CodeBlock
import dev.terncode.feature.thread.model.RBlock
import dev.terncode.feature.thread.model.RenderList
import dev.terncode.feature.thread.model.Shown
import dev.terncode.feature.thread.model.StatusBlock
import dev.terncode.feature.thread.model.TextBlock
import dev.terncode.feature.thread.model.WorkBlock
import dev.terncode.feature.thread.ui.BlockCell
import dev.terncode.feature.thread.ui.Item
import dev.terncode.design.overlay.Anchor
import dev.terncode.feature.thread.ui.ItemActions
import dev.terncode.feature.thread.ui.QueueChips
import dev.terncode.feature.thread.ui.runStop
import dev.terncode.feature.thread.view.AttachmentMark
import dev.terncode.feature.thread.view.Outgoing
import dev.terncode.feature.thread.view.SendLine
import dev.terncode.feature.thread.view.ViewChange
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** Real composition without a screen: what an item composes, and that an update composes nothing. */
class CompositionTest {
    private val all = listOf(ViewChange.EVERYTHING)

    private object Actions : ItemActions {
        @androidx.compose.runtime.Composable
        override fun Rendered(theme: dev.terncode.design.tokens.Theme, page: dev.terncode.feature.thread.model.PageRef, modifier: androidx.compose.ui.Modifier) = Unit
        override fun openPage(page: dev.terncode.feature.thread.model.PageRef) = Unit
        override fun openAgent(card: dev.terncode.feature.thread.model.AgentCard) = Unit
        @androidx.compose.runtime.Composable
        override fun Drawing(theme: dev.terncode.design.tokens.Theme, b: dev.terncode.feature.thread.model.CodeBlock, plain: @androidx.compose.runtime.Composable () -> Unit) = plain()

        override fun copyCode(b: CodeBlock) = Unit
        override fun openCode(b: CodeBlock) = Unit
        override fun openPatch(path: String, diff: String) = Unit
        override fun copyReply(b: ActsBlock) = Unit
        override fun copyText(text: String) = Unit
        override fun fork(b: ActsBlock) = Unit
        override fun openFile(file: AttachmentMark) = Unit
        override fun discard(messageId: String, warning: String, at: Anchor) = Unit
        override fun tap(cell: BlockCell, at: Offset) = Unit
        override fun hold(cell: BlockCell, at: Offset, where: LayoutCoordinates) = false
        override fun SemanticsPropertyReceiver.speak(cell: BlockCell) = true
    }

    private fun model() = ThreadModel(FakeThreadSource(FakeThreads.frame("queue"), FakeTails(), 0) { FakeLoad(FakeView(emptyList())) })

    private fun blocks(list: RenderList): List<RBlock> = (0 until list.size).map { list[it] }

    private fun reply(text: String, streaming: Boolean = true): RBlock = blocks(timeline().apply(TestView(listOf(Make.agent("1", text, streaming))), all).list).last { it !is ActsBlock }

    @Test
    fun `every kind of item composes`() {
        val out = File(System.getProperty("tern.counts")).also { it.parentFile.mkdirs() }
        val thread = timeline().apply(FakeThreads.view("queue").let { TestView(it.rows, it.runs) }, all).list
        val shown = Shown()
        thread.entries.filter { it.blocks[0] is WorkBlock }.forEach { shown.toggleGroup(it) }
        shown.setOutgoing(listOf(Outgoing("o", "hello", line = SendLine("Not delivered", dev.terncode.feature.thread.view.SendTone.Bad, dev.terncode.feature.thread.view.SendMark.Failed, retry = "Retry", edit = true))))
        val rich = timeline().apply(
            TestView(
                listOf(
                    Make.user("1", "Look", "attachments" to listOf(mapOf("id" to "a", "type" to "image", "name" to "p.png"), mapOf("id" to "b", "type" to "file", "name" to "f.csv"))),
                    Make.agent("2", "p\n\n# h\n\n- l\n\n```kt\nc\n```\n\n```diff path=a\n+b\n```\n\n| a |\n|---|\n| b |\n\n---\n\n![x](y.png)"),
                    Make.row(Make.item("system_notice", "3", "message" to "careful")), Make.row(Make.item("telepathy", "4", "title" to "t")),
                    Make.row(Make.item("user_input_request", "5", "requestId" to "r", "questions" to listOf(mapOf("id" to "q", "question" to "Which?")), "questionAnswer" to mapOf("answers" to mapOf("q" to "That")))),
                    Make.agent("6", "end"), Make.user("7", "Go on", "createdBy" to "agent", "senderThreadId" to "t-9"),
                ),
            ),
            all,
        ).list
        val seen = LinkedHashSet<String>()
        for (b in blocks(shown.of(thread)) + blocks(rich)) {
            val model = model()
            Headless { Item(DarkTheme, model, b, remember { model.cell(b) }, Actions) }.use {
                val counts = it.take()
                if (seen.add(b.javaClass.simpleName)) out.appendText("item ${b.javaClass.simpleName}: $counts\n")
                it.frames(3)
                assertTrue(counts.composables < 60, "$b: $counts")
            }
        }
        assertEquals(14, seen.size, "$seen")
        assertTrue(StatusBlock::class.java.simpleName in seen)
    }

    @Test
    fun `an update of a growing paragraph or piece of code composes nothing`() {
        for ((from, to) in listOf("Some words" to "Some words and more", "```kotlin\nval a" to "```kotlin\nval a = 1\nval b", "```diff\n+a" to "```diff\n+a\n-b")) {
            val model = model()
            val first = reply(from)
            val cell = model.cell(first)
            Headless { Item(DarkTheme, model, first, remember { cell }, Actions) }.use { ui ->
                ui.frames(2)
                ui.take()
                val next = reply(to)
                assertEquals(first.key, next.key)
                cell.show(next)
                ui.frames(2)
                val counts = ui.take()
                assertEquals(0, counts.composables, "$from: $counts")
                assertEquals(0, counts.made)
            }
        }
    }

    @Test
    fun `a work line that goes on composes its words only when its step changes`() {
        fun work(command: String, status: String) = blocks(
            timeline().apply(TestView(listOf(Make.command("1", command, "status" to "running")), runs = listOf(Make.run(status = status))), all).list,
        ).single()
        val model = model()
        val first = work("a", "running")
        val cell = model.cell(first)
        Headless { Item(DarkTheme, model, first, remember { cell }, Actions) }.use { ui ->
            ui.frames(2)
            ui.take()
            cell.show(work("b", "running"))
            ui.frames(2)
            val counts = ui.take()
            assertTrue(counts.composables in 1..10, "$counts")
            // The live line goes when the run ends: that is another content.
            cell.show(work("b", "completed"))
            ui.frames(2)
            assertTrue(ui.take().composables > 0)
        }
    }

    @Test
    fun `no stop and no chips while nothing goes on`() {
        val model = model()
        Headless {
            check(runStop(model, rememberOverlays()) == null)
            QueueChips(DarkTheme, model, rememberOverlays())
        }.use { assertEquals(0, it.take().made) }
    }

    @Test
    fun `a block that becomes another kind of item is told to the list`() {
        val a = timeline().apply(TestView(listOf(Make.agent("1", "| a | b |", true))), all).list
        val t = timeline()
        t.apply(TestView(listOf(Make.agent("1", "| a | b |", true))), all)
        val b = t.apply(TestView(listOf(Make.agent("1", "| a | b |\n|---|---|\n| 1 | 2 |", true))), listOf(ViewChange(replaced = intArrayOf(0)))).list
        assertEquals(a[0].key, b[0].key)
        assertTrue(a[0] is TextBlock && b[0] !is TextBlock)
        assertTrue(!dev.terncode.feature.thread.model.ListDelta.between(a, b).sameItems)
    }
}
