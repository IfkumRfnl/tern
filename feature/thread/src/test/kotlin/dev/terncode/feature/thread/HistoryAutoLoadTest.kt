package dev.terncode.feature.thread

import dev.terncode.feature.thread.model.CodeLabels
import dev.terncode.feature.thread.model.HistoryAutoLoad
import dev.terncode.feature.thread.model.HistoryEdge
import dev.terncode.feature.thread.model.HistoryView
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HistoryAutoLoadTest {
    private val room = 2_000f

    private fun at(above: Float, ms: Long, held: Boolean = false) = HistoryView(above, room, Float.MAX_VALUE, ms * 1_000_000, held)

    private fun edge(first: String, loading: Boolean = false, failed: Boolean = false, more: Boolean = true) = HistoryEdge(more, loading, failed, first)

    @Test
    fun `scrolling up near the top asks for one page, not again while it is on its way`() {
        val auto = HistoryAutoLoad()
        // 1.25 screens = 2500 px: farther than that at rest is not near.
        assertFalse(auto.scrolled(-2f, at(4_000f, 0), edge("a")))
        // Going down never asks, however near.
        assertFalse(auto.scrolled(10f, at(500f, 1_000), edge("a")))
        assertTrue(auto.scrolled(-10f, at(2_400f, 2_000), edge("a")))
        assertFalse(auto.scrolled(-10f, at(2_300f, 2_016), edge("a")))
        auto.synced(at(2_300f, 2_020), edge("a", loading = true))
        assertFalse(auto.scrolled(-10f, at(2_200f, 2_040), edge("a", loading = true)))
        // A held list (a jump to a message) asks for nothing.
        val held = HistoryAutoLoad()
        assertFalse(held.scrolled(-10f, at(100f, 0, held = true), edge("a")))
    }

    @Test
    fun `a page that came is followed while the top is still near, at most four in a row, and an error stops it`() {
        val auto = HistoryAutoLoad()
        var first = 0
        assertTrue(auto.scrolled(-10f, at(100f, 0), edge("p$first")))
        var ms = 10L
        var asked = 1
        repeat(6) {
            auto.synced(at(100f, ms), edge("p$first", loading = true))
            first++
            auto.synced(at(100f, ms + 50), edge("p$first"))
            if (auto.settled(at(100f, ms + 60), edge("p$first"))) asked++
            ms += 100
        }
        assertEquals(HistoryAutoLoad.MOST_IN_A_ROW, asked)
        // Not near enough to go on by itself: max(500, 0.75 screens) = 1500 px.
        val far = HistoryAutoLoad()
        assertTrue(far.scrolled(-10f, at(2_000f, 0), edge("x")))
        far.synced(at(2_000f, 50), edge("y"))
        assertFalse(far.settled(at(2_000f, 60), edge("y")))
        // A failed page: nothing until the error is gone.
        val failing = HistoryAutoLoad()
        assertFalse(failing.scrolled(-10f, at(100f, 0), edge("a", failed = true)))
        assertFalse(failing.scrolled(-10f, at(90f, 16), edge("a", failed = true)))
        assertEquals(HistoryAutoLoad.Phase.PausedError, failing.phase)
    }

    @Test
    fun `the reach grows with the speed of the scroll up to its cap`() {
        assertEquals(700f, HistoryAutoLoad.reach(400f), 0.01f)
        assertEquals(2_500f, HistoryAutoLoad.reach(2_000f), 0.01f)
        assertEquals(1_300f, HistoryAutoLoad.reach(400f, speed = 1_000f), 0.01f)
        assertEquals(2_400f, HistoryAutoLoad.reach(400f, speed = 8_000f), 0.01f)
        // A short list: within 65 % of what it can scroll.
        assertEquals(650f, HistoryAutoLoad.reach(400f, farthest = 1_000f), 0.01f)
    }

    @Test
    fun `a code block names its language as T3 does`() {
        assertEquals("C++", CodeLabels.of("cpp"))
        assertEquals("C#", CodeLabels.of("CSharp"))
        assertEquals("Objective-C", CodeLabels.of("objc"))
        assertEquals("Kotlin", CodeLabels.of("kotlin"))
        assertEquals("JSON", CodeLabels.of("JSON"))
        assertEquals("", CodeLabels.of(""))
    }
}
