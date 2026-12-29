package dev.terncode.feature.thread

import dev.terncode.feature.thread.fake.Make
import dev.terncode.feature.thread.model.ActsBlock
import dev.terncode.feature.thread.model.DetailsBlock
import dev.terncode.feature.thread.model.Entry
import dev.terncode.feature.thread.model.EntryKind
import dev.terncode.feature.thread.model.Prose
import dev.terncode.feature.thread.model.RBlock
import dev.terncode.feature.thread.model.Shown
import dev.terncode.feature.thread.model.TailCodec
import dev.terncode.feature.thread.model.TextBlock
import dev.terncode.feature.thread.view.ViewChange
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

/** A `<details>` in a message is a fold: what it holds is hidden until a tap, and nothing around it is lost. */
class DetailsTest {
    private val all = listOf(ViewChange.EVERYTHING)
    private val reply = "Before\n\n<details>\n<summary>Logs</summary>\n\nline one\n\nline two\n</details>\n\n> a quote after it\n\nAfter"

    private fun words(blocks: List<RBlock>) = blocks.filter { it !is ActsBlock }
        .map { (it as? DetailsBlock)?.let { d -> "[${d.label.text}${if (d.open) " open" else ""}]" } ?: (it as TextBlock).text.text }

    private fun prose(entries: List<Entry>) = entries.first { it.kind == EntryKind.Prose }

    @Test
    fun `a fold hides what it holds, keeps what is around it, and a nested one stays inside`() {
        assertEquals(listOf("Before", "[Logs]", "a quote after it", "After"), words(Prose.agent("m", reply, streaming = false).shown))
        val nested = "<details>\n<summary>Outer</summary>\n\ntop\n\n<details>\n<summary>Inner</summary>\n\ndeep\n</details>\n</details>"
        val outer = Prose.agent("m", nested, streaming = false).shown.single() as DetailsBlock
        assertEquals(listOf("top", "[Inner]"), words(outer.body))
    }

    @Test
    fun `a tap opens it in the thread and the next closes it, also one written open`() {
        val list = timeline().apply(TestView(listOf(Make.user("1", "Go"), Make.agent("2", reply))), all).list
        val entry = prose(list.entries)
        val shown = Shown()
        shown.toggleDetails(entry.blocks.filterIsInstance<DetailsBlock>().single().key)
        assertEquals(listOf("Before", "[Logs open]", "line one", "line two", "a quote after it", "After"), words(prose(shown.of(list).entries).blocks))
        shown.toggleDetails(entry.blocks.filterIsInstance<DetailsBlock>().single().key)
        assertSame(entry, prose(shown.of(list).entries))

        val written = timeline().apply(TestView(listOf(Make.agent("3", "<details open>\n\nseen\n</details>\n\nend"))), all).list
        val e = prose(written.entries)
        assertEquals(listOf("[Details open]", "seen", "end"), words(e.blocks))
        shown.toggleDetails(e.blocks.filterIsInstance<DetailsBlock>().single().key)
        assertEquals(listOf("[Details]", "end"), words(prose(shown.of(written).entries).blocks))
    }

    @Test
    fun `the tail can keep a thread with a fold`() {
        val list = timeline().apply(TestView(listOf(Make.agent("2", reply))), all).list
        val tail = TailCodec.decode(TailCodec.encode(list, 1))!!
        assertEquals(4, prose(tail.entries).blocks.filterIsInstance<TextBlock>().size)
    }
}
