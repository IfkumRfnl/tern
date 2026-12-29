package dev.terncode.feature.pulls

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class LinkedPullsTest {
    private fun link(number: Int, state: String?, title: String = "Fix it", draft: Boolean = false) =
        LinkedPullFacts("https://github.com/o/r/pull/$number", number, state, draft, title)

    @Test
    fun `open ones and those not read yet come first, each with its state and title`() {
        val lines = LinkedPulls.lines(listOf(link(1, "merged"), link(2, "open", draft = true), link(3, null), link(4, "closed"), link(5, "open")))
        assertEquals(listOf("PR #2", "PR #3", "PR #5", "PR #1", "PR #4"), lines.map { it.title })
        assertEquals(listOf("Draft · Fix it", "Waiting for host state", "Open · Fix it", "Merged · Fix it", "Closed · Fix it"), lines.map { it.subtitle })
        assertEquals("3 open · 5 linked", LinkedPulls.overflow(lines))
        assertEquals("MR #7", LinkedPulls.title("https://gitlab.com/o/r/-/merge_requests/7", 7))
    }

    @Test
    fun `a long title is cut to 44 without splitting a character`() {
        val cut = LinkedPulls.subtitle(link(1, "open", "A".repeat(35) + "👩‍💻 and more"))
        assertEquals("Open · " + "A".repeat(35) + "…", cut)
        assertEquals(44, LinkedPulls.subtitle(link(1, "open", "x".repeat(60))).length)
    }
}
