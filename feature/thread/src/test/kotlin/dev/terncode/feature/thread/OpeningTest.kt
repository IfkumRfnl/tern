package dev.terncode.feature.thread

import dev.terncode.feature.thread.fake.Make
import dev.terncode.feature.thread.model.ListDelta
import dev.terncode.feature.thread.model.RenderList
import dev.terncode.feature.thread.model.TailCodec
import dev.terncode.feature.thread.view.RowsMoved
import dev.terncode.feature.thread.view.ViewChange
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The first frames of a thread: its tail, its end, then all of it, without anything moving. */
class OpeningTest {
    private val all = listOf(ViewChange.EVERYTHING)

    private fun rows(n: Int) = (1..n).map { if (it % 5 == 0) Make.user("$it", "ask $it") else if (it % 3 == 0) Make.command("$it", "c") else Make.agent("$it", "reply $it\n\n" + "words ".repeat(60)) }

    private fun keys(list: RenderList) = (0 until list.size).map { list[it].key to list[it].top }

    @Test
    fun `the end comes first and the rest joins it in slices`() {
        val view = TestView(rows(200))
        val whole = timeline().apply(view, all).list
        val t = timeline()
        val first = t.apply(view, all, 2_000).list
        assertTrue(first.entries.size in 2..20, "${first.entries.size}")
        assertTrue(t.hasRest)
        assertEquals(keys(whole).takeLast(first.size), keys(first))
        var slices = 0
        var done: RenderList? = null
        while (done == null) {
            done = t.more(10_000)?.list
            slices++
        }
        assertTrue(slices in 3..40, "$slices")
        assertFalse(t.hasRest)
        assertNull(t.more(10_000))
        assertEquals(keys(whole), keys(done))
        // What was on screen is the very same.
        for (i in 1..first.entries.size) assertSame(first.entries[first.entries.size - i], done.entries[done.entries.size - i])
    }

    @Test
    fun `a change that comes before the rest is made makes all of it`() {
        val view = TestView(rows(100))
        val t = timeline()
        val first = t.apply(view, all, 500).list
        val next = TestView(view.rows + Make.agent("new", "x"))
        val list = t.apply(next, listOf(ViewChange(moved = listOf(RowsMoved(100, 0, 1)))), 500).list
        assertFalse(t.hasRest)
        assertEquals(keys(timeline().apply(next, all).list), keys(list))
        assertSame(first.entries[first.entries.size - 2], list.entries[list.entries.size - 3])
    }

    @Test
    fun `the window takes the place of the tail block by block`() {
        val view = TestView(rows(100))
        val tail = TailCodec.decode(TailCodec.encode(timeline().apply(view, all).list, 1))!!
        val t = timeline()
        t.startFrom(tail)
        val first = t.apply(view, all, 1_000).list
        for (i in 1..first.size) assertSame(tail[tail.size - i], first[first.size - i], "${first[first.size - i]}")
        val whole = generateSequence { t.more(5_000) ?: if (t.hasRest) Unit else null }.last().let { t.apply(view, listOf(ViewChange())).list }
        // The first entry of the tail has another one above it now; its room may differ, everything else is taken over.
        for (i in 1..tail.size - tail.entries.first().blocks.size) assertSame(tail[tail.size - i], whole[whole.size - i])
    }

    @Test
    fun `a tail that has changed meanwhile keeps its keys`() {
        val before = TestView(rows(60) + Make.agent("last", "half of", true))
        val tail = TailCodec.decode(TailCodec.encode(timeline().apply(before, all).list, 1))!!
        val t = timeline()
        t.startFrom(tail)
        val now = t.apply(TestView(rows(60) + Make.agent("last", "half of it is written")), all).list
        val shared = tail.entries.map { it.key }.intersect(now.entries.map { it.key }.toSet())
        assertEquals(tail.entries.size, shared.size)
        assertNotNull(ListDelta.between(tail, now))
        assertTrue(now[now.size - 2].key == tail[tail.size - 1].key || now[now.size - 1].key == tail[tail.size - 1].key)
    }
}
