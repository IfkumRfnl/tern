package dev.terncode.nav

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BackStackTest {
    private val stack = BackStack("inbox")

    private fun arrive() {
        stack.top.settled = true
    }

    @Test
    fun `the root never leaves`() {
        assertFalse(stack.canPop)
        assertNull(stack.pop())
        assertEquals(1, stack.size)
    }

    @Test
    fun `one back is one step, and what leaves no longer counts`() {
        stack.push("thread")
        arrive()
        stack.push("usage")
        arrive()
        val left = stack.pop()!!
        assertEquals("usage", left.value)
        assertEquals("thread", stack.top.value)
        assertEquals(2, stack.size)
        // A second back while the first one is still moving.
        assertEquals("thread", stack.pop()!!.value)
        assertEquals("inbox", stack.top.value)
        assertFalse(stack.canPop)
        assertNull(stack.pop())
        assertEquals(3, stack.entries.size)
        stack.gone(left)
        assertEquals(listOf("inbox", "thread"), stack.entries.map { it.value })
    }

    @Test
    fun `a second tap on the same row opens one screen`() {
        assertTrue(stack.push("thread"))
        assertFalse(stack.push("thread"))
        assertEquals(2, stack.size)
        // Leaving and opening it again is another screen.
        val first = stack.pop()!!
        assertTrue(stack.push("thread"))
        assertNotEquals(first.id, stack.top.id)
    }

    @Test
    fun `the inbox keeps its entry`() {
        val root = stack.top
        stack.push("thread")
        arrive()
        stack.gone(stack.pop()!!)
        assertSame(root, stack.top)
    }

    @Test
    fun `what is below a screen that has arrived is not drawn, until it moves again`() {
        stack.push("thread")
        assertTrue(stack.isVisible(0))
        arrive()
        assertFalse(stack.isVisible(0))
        assertTrue(stack.isVisible(1))
        stack.push("usage")
        assertFalse(stack.isVisible(0))
        assertTrue(stack.isVisible(1))
        arrive()
        assertFalse(stack.isVisible(1))
        stack.pop()
        assertTrue(stack.isVisible(1))
        assertFalse(stack.isVisible(0))
    }

    @Test
    fun `comes back after the process died, once`() {
        stack.restore(listOf("thread", "usage"))
        assertEquals(listOf("inbox", "thread", "usage"), stack.staying.map { it.value })
        stack.restore(listOf("other"))
        assertEquals(3, stack.size)
        assertFalse(stack.isVisible(0))
    }

    @Test
    fun `a screen that was gone already is not removed twice`() {
        stack.push("thread")
        val e = stack.pop()!!
        stack.gone(e)
        stack.gone(e)
        assertEquals(1, stack.entries.size)
    }
}

class DestinationTest {
    @Test
    fun `every destination survives a line of text`() {
        for (d in listOf(
            Destination.Inbox, Destination.Usage, Destination.Settings, Destination.Pairing, Destination.NewThread(), Destination.NewThread("e 1", "p/2"),
            Destination.Thread("studio", "a/b c%2F+ü"),
        )) assertEquals(d, Destination.decode(d.encode()))
    }

    @Test
    fun `what this version does not know is left out`() {
        assertNull(Destination.decode("terminal/1"))
        assertNull(Destination.decode("thread/only-one"))
        assertNull(Destination.decode(""))
    }
}

class RegistryTest {
    private enum class Key { A, B }

    @Test
    fun `nothing is made or recorded until it is touched, and then once`() {
        val ledger = LoadLedger()
        var made = 0
        val registry = FeatureRegistry(ledger, mapOf(Key.A to { made++; "a" }))
        assertEquals(emptyList<String>(), ledger.loaded)
        assertEquals(0, made)
        assertEquals("a", registry[Key.A])
        assertSame(registry[Key.A], registry[Key.A])
        assertEquals(listOf("A"), ledger.loaded)
        assertEquals(1, made)
        assertThrows(IllegalStateException::class.java) { registry[Key.B] }
        assertEquals(listOf("A"), ledger.loaded)
    }
}

class BackMotionTest {
    @Test
    fun `the numbers of the prototype`() {
        assertEquals(ScreenPose(1000f), BackMotion.aside(1000f))
        val held = BackMotion.held(500f, 1000f)
        assertEquals(210f, held.x, 0.01f)
        assertEquals(0.92f, held.scale, 0.001f)
        assertEquals(0.5f, held.dim, 0.001f)
        assertEquals(0.9f, BackMotion.held(700f, 1000f).scale, 0.001f)
        assertEquals(1f, held.alpha)
    }

    @Test
    fun `from the right edge everything goes the other way`() {
        val held = BackMotion.held(-500f, 1000f)
        assertEquals(-210f, held.x, 0.01f)
        assertEquals(-1000f, BackMotion.thrown(held, 1000f).x, 0.01f)
        assertEquals(1000f, BackMotion.thrown(BackMotion.held(10f, 1000f), 1000f).x, 0.01f)
    }

    @Test
    fun `the screen below goes along a little, and is back in its place when the one above has gone`() {
        assertEquals(-240f, BackMotion.under(0f, 1000f), 0.01f)
        assertEquals(0f, BackMotion.under(1000f, 1000f), 0.01f)
        assertEquals(0f, BackMotion.under(-1000f, 1000f), 0.01f)
    }

    @Test
    fun `half way is half way`() {
        val mid = BackMotion.aside(100f).towards(BackMotion.Rest, 0.5f)
        assertEquals(50f, mid.x, 0.01f)
        assertEquals(1f, mid.alpha)
    }
}
