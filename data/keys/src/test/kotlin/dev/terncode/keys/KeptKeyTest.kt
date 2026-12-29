package dev.terncode.keys

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class KeptKeyTest {
    private class Shelf(var key: Any? = null) : KeyShelf<Any> {
        var made = 0
        var deleted = 0
        var fails = false

        override fun find(): Any? {
            if (fails) error("busy")
            return key
        }

        override fun make(): Any {
            made++
            return Any().also { key = it }
        }

        override fun delete() {
            deleted++
            key = null
        }
    }

    private class Mark(override var isThere: Boolean = false, override var missed: Missed? = null) : MadeMark {
        override fun put() {
            isThere = true
        }

        override fun remove() {
            isThere = false
        }
    }

    private var now = 1_000_000L

    private fun start(shelf: Shelf, mark: Mark) = KeptKey(shelf, mark) { now }

    @Test
    fun `the first use makes a key and notes it`() {
        val shelf = Shelf()
        val mark = Mark()
        val kept = start(shelf, mark)
        assertSame(kept.get(), kept.get())
        assertEquals(1, shelf.made)
        assertTrue(mark.isThere)
    }

    @Test
    fun `a key that is there is taken, and noted if it was not`() {
        val shelf = Shelf(Any())
        val mark = Mark()
        assertSame(shelf.key, start(shelf, mark).get())
        assertEquals(0, shelf.made)
        assertTrue(mark.isThere)
    }

    @Test
    fun `a keystore that fails makes no new key, however long`() {
        val shelf = Shelf().apply { fails = true }
        val mark = Mark(isThere = true)
        repeat(9) {
            assertThrows(IllegalStateException::class.java) { start(shelf, mark).get() }
            now += 600_000
        }
        assertEquals(0, shelf.made)
    }

    @Test
    fun `however often it is asked in one busy moment, a key that was made is not replaced, and is used when it comes back`() {
        val shelf = Shelf()
        val mark = Mark(isThere = true)
        val kept = start(shelf, mark)
        repeat(500) { assertThrows(KeyMissing::class.java) { kept.get() } }
        now += 599_000
        repeat(500) { assertThrows(KeyMissing::class.java) { kept.get() } }
        assertEquals(0, shelf.made)
        shelf.key = Any()
        assertSame(shelf.key, kept.get())
        assertNull(mark.missed, "counted anew the next time")
        assertEquals(0, shelf.made)
    }

    @Test
    fun `one that stays gone for ten minutes is replaced`() {
        val shelf = Shelf()
        val kept = start(shelf, Mark(isThere = true))
        assertThrows(KeyMissing::class.java) { kept.get() }
        now += 600_000
        assertSame(kept.get(), shelf.key)
        assertEquals(1, shelf.made)
    }

    @Test
    fun `one that is gone in three starts is replaced in the third`() {
        val shelf = Shelf()
        val mark = Mark(isThere = true)
        repeat(2) {
            val kept = start(shelf, mark)
            repeat(50) { assertThrows(KeyMissing::class.java) { kept.get() } }
            now += 1_000
        }
        assertEquals(0, shelf.made)
        assertSame(start(shelf, mark).get(), shelf.key)
        assertEquals(1, shelf.made)
        assertNull(mark.missed)
    }

    @Test
    fun `two starts without it and one with it count for nothing`() {
        val shelf = Shelf()
        val mark = Mark(isThere = true)
        repeat(2) { assertThrows(KeyMissing::class.java) { start(shelf, mark).get() } }
        shelf.key = Any()
        start(shelf, mark).get()
        shelf.key = null
        now += 600_000
        repeat(2) { assertThrows(KeyMissing::class.java) { start(shelf, mark).get() } }
        assertEquals(0, shelf.made)
    }

    @Test
    fun `a clock that is set back does not shorten the ten minutes, and one that is wrong does not end them`() {
        val shelf = Shelf()
        val mark = Mark(isThere = true)
        val kept = start(shelf, mark)
        assertThrows(KeyMissing::class.java) { kept.get() }
        now -= 5_000_000
        assertThrows(KeyMissing::class.java) { kept.get() }
        now += 599_999
        assertThrows(KeyMissing::class.java) { kept.get() }
        assertEquals(0, shelf.made)
    }

    @Test
    fun `a reset makes a new key at the next use, also of one that only fails`() {
        val shelf = Shelf(Any())
        val mark = Mark(isThere = true, missed = Missed(2, 1))
        val kept = start(shelf, mark)
        val old = kept.get()
        shelf.fails = true
        kept.reset()
        assertEquals(1, shelf.deleted)
        assertEquals(false to null, mark.isThere to mark.missed)
        assertThrows(IllegalStateException::class.java) { kept.get() }
        shelf.fails = false
        assertNotSame(old, kept.get())
        assertEquals(1, shelf.made)
        assertTrue(mark.isThere)
    }
}
