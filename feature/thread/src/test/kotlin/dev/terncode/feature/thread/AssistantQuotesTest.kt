package dev.terncode.feature.thread

import dev.terncode.feature.thread.model.AssistantQuotes
import dev.terncode.feature.thread.model.Prose
import dev.terncode.feature.thread.model.TextBlock
import dev.terncode.markdown.LevelKind
import dev.terncode.markdown.TargetKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class AssistantQuotesTest {
    private fun link(words: String, comment: String = "") =
        "[Assistant quote](t3-citation://v1/env/thread/msg?text=$words&start=0&end=9${if (comment.isEmpty()) "" else "&comment=$comment"})"

    /** Each block with ">" where it is a quote. */
    private fun shown(text: String) = Prose.user("k", text, emptyList()).filterIsInstance<TextBlock>().map { b ->
        (if (b.nest.depth > 0 && b.nest.kind(0) == LevelKind.QUOTE) "> " else "") + b.text.text
    }

    @Test
    fun `a quote shows its words, and what was said about it stands under it`() {
        assertEquals(listOf("> One [x] *y* https://a.b/c_d", "why?"), shown(link("One+%5Bx%5D%0A*y*+https%3A%2F%2Fa.b%2Fc_d") + " why?"))
        assertEquals(listOf("> One", "> Two", "> Three", "Not this"), shown(link("One") + " " + link("Two") + "\n" + link("Three", "Not+this")))
        assertEquals(listOf("About “One”, no"), shown("About ${link("One")}, no"))
        val block = Prose.user("k", link("One"), emptyList()).single() as TextBlock
        assertEquals(TargetKind.CITATION, block.text.target(0)?.kind)
    }

    @Test
    fun `one line of a message says the quote in plain words`() {
        assertEquals("“One” why? “Two” no", AssistantQuotes.plain("${link("One")} why? ${link("Two", "no")}"))
        assertEquals("```\n${link("One")}\n```", AssistantQuotes.shown("```\n${link("One")}\n```"))
    }
}
