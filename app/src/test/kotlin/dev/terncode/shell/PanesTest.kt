package dev.terncode.shell

import android.view.KeyEvent
import dev.terncode.nav.BackStack
import dev.terncode.nav.Destination
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PanesTest {
    private val thread = Destination.Thread("e", "t")
    private val files = Destination.At(FeatureKey.Files, "e")

    private fun state(dp: Int, high: Int = 800, vararg above: Destination) = BackStack<Destination>(Destination.Inbox).let { stack ->
        stack.restore(above.toList())
        stack to PaneState(stack).apply { panes = Panes.of(dp, high, 1f) }
    }

    @Test
    fun `a phone has one, a tablet two, a wide one three`() {
        assertFalse(Panes.of(411, 900, 1f).wide)
        assertTrue(Panes.of(600, 900, 1f).wide)
        assertEquals(0, Panes.of(700, 900, 1f).tools)
        assertTrue(Panes.of(1280, 800, 1f).tools > 0)
        // On its side a phone is too low for three.
        assertEquals(0, Panes.of(872, 392, 1f).tools)
    }

    @Test
    fun `one above the other in a narrow window`() {
        val (stack, s) = state(411, 900, thread, files)
        assertEquals(listOf(Pane(0, 411), Pane(0, 411), Pane(0, 411)), stack.entries.map(s::of))
        assertEquals(listOf(false, false, true), stack.entries.indices.map(s::isVisible))
        assertFalse(s.isFront(Destination.Inbox))
    }

    @Test
    fun `a tool stands beside its thread, and what is no tool covers both`() {
        val (stack, s) = state(1280, 800, thread, files)
        assertEquals(listOf(0, 1, 2), stack.entries.map(s::column))
        assertEquals(listOf(true, true, true), stack.entries.indices.map(s::isVisible))
        val all = stack.entries.map(s::of)
        assertEquals(1280, all.sumOf { it.width })
        assertEquals(all[1].x + all[1].width, all[2].x)
        assertTrue(s.isFront(thread) && s.isFront(files) && s.isFront(Destination.Inbox))

        val (over, t) = state(1280, 800, thread, files, Destination.Settings)
        assertEquals(listOf(true, false, false, true), over.entries.indices.map(t::isVisible))
        assertEquals(1280 - t.panes.list, t.of(over.top).width)
        assertFalse(t.isFront(thread))
    }

    @Test
    fun `in two panes a tool covers its thread`() {
        val (stack, s) = state(700, 900, thread, files)
        assertEquals(listOf(true, false, true), stack.entries.indices.map(s::isVisible))
        stack.show(Destination.Thread("e", "u"))
        assertEquals(2, stack.size)
    }

    @Test
    fun `keys of the app`() {
        assertEquals(KeyCommand.Jump to 2, KeyCommand.of(KeyEvent.KEYCODE_3, ctrl = true, shift = false, alt = false))
        assertEquals(KeyCommand.Palette to 0, KeyCommand.of(KeyEvent.KEYCODE_K, true, false, false))
        // A copy in a field is the field's.
        assertNull(KeyCommand.of(KeyEvent.KEYCODE_C, true, false, false))
        assertNull(KeyCommand.of(KeyEvent.KEYCODE_K, true, false, true))
        assertNull(KeyCommand.of(KeyEvent.KEYCODE_K, false, false, false))
    }
}
