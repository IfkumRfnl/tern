package dev.terncode.design.page

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Paths keep their edge spaces (T3 #47804): a folder may be called "quill ". */
class AskingTest {
    @Test
    fun `words are trimmed and a path is kept as typed`() {
        assertEquals("plan", givenOf("  plan ", exact = false))
        assertEquals("/srv/quill ", givenOf("/srv/quill ", exact = true))
        assertEquals(" notes.md", givenOf(" notes.md", exact = true))
        assertEquals("", givenOf("   ", exact = true))
        assertEquals("", givenOf("", exact = true))
    }
}
