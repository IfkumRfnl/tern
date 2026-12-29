package dev.terncode.feature.composer

import dev.terncode.feature.composer.model.trimMessageText
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SendTextTest {
    /** T3 trimMessageText: what is sent keeps the indentation of code or an outline, never of a slash command. */
    @Test
    fun `sent words keep the first line's indentation only where more lines follow`() {
        assertEquals("    val a = 1\n    val b = 2", trimMessageText("\n  \n    val a = 1\n    val b = 2  \n\n"))
        assertEquals("hello", trimMessageText("   hello   "))
        assertEquals("/review\n  the diff", trimMessageText("\n  /review\n  the diff\n"))
        assertEquals("", trimMessageText(" \n\t\n "))
    }

    /** T3 useCompactComposerEditor: one line that fits stays in the row; the wider editor cannot send it back and forth. */
    @Test
    fun `the draft leaves the one row past a line or past the row's width`() {
        assertFalse(compactExpanded(hasText = false, lines = 3, widest = 0f, compactWidth = 500))
        assertFalse(compactExpanded(hasText = true, lines = 1, widest = 300f, compactWidth = 500))
        assertTrue(compactExpanded(hasText = true, lines = 2, widest = 0f, compactWidth = 500))
        // Laid out in the expanded editor on one line, but wider than the row it came from: it stays expanded.
        assertTrue(compactExpanded(hasText = true, lines = 1, widest = 620f, compactWidth = 500))
        assertFalse(compactExpanded(hasText = true, lines = 1, widest = 620f, compactWidth = 0))
        // It uses the row up to the caret's room at its end.
        assertFalse(compactExpanded(hasText = true, lines = 1, widest = 497f, compactWidth = 500, slack = 2f))
        assertTrue(compactExpanded(hasText = true, lines = 1, widest = 499f, compactWidth = 500, slack = 2f))
    }
}
