package dev.terncode.feature.browser

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The proxy comes late: what it was set for may be over by then, and a load would go to another machine. */
class ProxyTurnsTest {
    private val turns = ProxyTurns<String>()
    private fun take(page: String) = checkNotNull(turns.take(page))

    @Test
    fun `from one page to another and back only the last proxy counts`() {
        val first = take("a")
        assertNull(turns.take("a"), "it waits already")
        assertFalse(turns.mayLoad("a"))
        val other = take("b")
        val again = take("a")
        for (late in listOf(first, other)) {
            assertFalse(turns.ready(late))
            assertFalse(turns.mayLoad("a") || turns.mayLoad("b"))
        }
        assertTrue(turns.ready(again))
        assertTrue(turns.mayLoad("a"))
        assertFalse(turns.mayLoad("b"))
        assertFalse(turns.ready(first))
        assertTrue(turns.mayLoad("a"))
    }

    @Test
    fun `a page that was closed or whose browser died has to ask anew`() {
        val before = take("a")
        assertTrue(turns.leave("a"))
        assertFalse(turns.ready(before))
        val next = take("a")
        assertFalse(turns.ready(before))
        assertFalse(turns.mayLoad("a"))
        assertTrue(turns.ready(next))
        // One that is not in front takes nothing from the one that is.
        assertFalse(turns.leave("b"))
        assertTrue(turns.mayLoad("a"))
        take("b")
        assertFalse(turns.mayLoad("a"))
        assertEquals("b", turns.now)
    }
}
