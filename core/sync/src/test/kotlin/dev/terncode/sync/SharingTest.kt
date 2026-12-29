package dev.terncode.sync

import dev.terncode.sync.Synthetic.send
import dev.terncode.sync.list.Chunked
import dev.terncode.sync.list.IdIndex
import dev.terncode.sync.thread.RowSplice
import dev.terncode.sync.thread.ThreadChange
import dev.terncode.sync.thread.ThreadData
import dev.terncode.sync.thread.ThreadSession
import dev.terncode.sync.thread.ThreadState
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** What an update leaves alone stays the same object, and the change that is told names exactly what differs. */
class SharingTest {
    private class Rig(snapshot: String = Synthetic.snapshot(items = 300)) {
        val transport = FakeTransport()
        val told = ArrayList<Pair<ThreadState, ThreadChange>>()
        val session = ThreadSession(Synthetic.THREAD, SyncPorts(transport, FakeHttp(), FakeStore(), FakeClock())) { state, change -> told += state to change }
        private var sequence = 1_000L

        init {
            session.open()
            session.connected(true)
            sink.send(snapshot, Synthetic.SYNCHRONIZED)
        }

        val sink get() = transport.threadSinks.last()
        val data: ThreadData get() = checkNotNull(session.state.data)

        /** The state before, the state after, and what was told about the difference. */
        fun event(type: String, payload: String): Triple<ThreadData, ThreadData, ThreadChange> {
            val before = data
            val count = told.size
            sink.send(Synthetic.event(++sequence, type, payload))
            assertEquals(count + 1, told.size, "one update is told once")
            return Triple(before, data, told.last().second)
        }
    }

    @Test
    fun `one streaming message changes two objects and two lists`() {
        val (before, after, change) = Rig().event("turn-item.updated", Synthetic.item(300, "More text"))
        assertNotSame(before.rows[299], after.rows[299])
        for (i in 0 until 299) {
            assertSame(before.rows[i], after.rows[i])
            assertSame(before.items[i], after.items[i])
        }
        assertSame(before.records, after.records)
        assertSame(before.thread, after.thread)
        assertSame(after.items[299], after.rows[299].item)
        assertEquals(listOf(299), change.replacedRows.toList())
        assertTrue(change.splices.isEmpty() && change.records.isEmpty() && !change.thread && !change.everything)
    }

    @Test
    fun `a message changes its record only`() {
        val (before, after, change) = Rig().event("message.updated", Synthetic.message(7, "Other"))
        assertSame(before.rows, after.rows)
        assertSame(before.items, after.items)
        assertSame(before.records.runs, after.records.runs)
        for (i in before.records.messages.indices) if (i != 6) assertSame(before.records.messages[i], after.records.messages[i])
        assertEquals("Other", after.records.messages[6].text)
        assertEquals(listOf("message-7"), change.records.map { it.id })
        assertTrue(change.splices.isEmpty())
    }

    @Test
    fun `a new row at the end or in the middle leaves every other row`() {
        val rig = Rig()
        val (before, after, change) = rig.event("turn-item.updated", Synthetic.item(400))
        assertEquals(listOf(RowSplice(300, 0, 1)), change.splices)
        for (i in 0 until 300) assertSame(before.rows[i], after.rows[i])
        val (_, middle, moved) = rig.event("turn-item.updated", Synthetic.item(1000).replace("\"ordinal\":1000", "\"ordinal\":150"))
        // Equal ordinals go by id, and item-1000 sorts before item-150.
        assertEquals(listOf(RowSplice(149, 0, 1)), moved.splices)
        assertEquals(302, middle.rows.size)
        for (i in 0 until 149) assertSame(after.rows[i], middle.rows[i])
        for (i in 149 until 301) assertSame(after.rows[i], middle.rows[i + 1])
        // Places moved, so the index is off by one for the rest.
        val (_, again, replaced) = rig.event("turn-item.updated", Synthetic.item(200, "Found"))
        assertEquals(listOf(200), replaced.replacedRows.toList())
        assertEquals("item-200", again.rows[200].sourceItemId)
    }

    @Test
    fun `a run that changes nothing about its rows does not touch them`() {
        val rig = Rig()
        val (_, checked) = rig.event("run.updated", Synthetic.run(status = "waiting"))
        val (before, after, change) = rig.event("run.updated", Synthetic.run(status = "completed"))
        assertSame(checked, before)
        assertSame(before.rows, after.rows)
        assertEquals(listOf("run-1"), change.records.map { it.id })
        val (_, gone, hidden) = rig.event("run.updated", Synthetic.run(status = "rolled_back"))
        assertTrue(gone.rows.isEmpty())
        assertEquals(listOf(RowSplice(0, after.rows.size, 0)), hidden.splices)
        assertSame(after.items, gone.items)
    }

    @Test
    fun `nothing is told when nothing can be seen`() {
        val rig = Rig()
        val count = rig.told.size
        rig.sink.send(Synthetic.event(5, "turn-item.updated", Synthetic.item(3, "Old")))
        rig.sink.send("""{"kind":"event","sequence":5000,"event":{"type":"cosmic.ray"}}""")
        assertEquals(count, rig.told.size)
        assertEquals(5000, rig.session.cursor)
        assertEquals(1, rig.session.unknownValues)
    }

    @Test
    fun `a batch is told as one change`() {
        val rig = Rig()
        val before = rig.told.size
        rig.sink.send(
            Synthetic.event(2001, "message.updated", Synthetic.message(1, "a")), Synthetic.event(2002, "turn-item.updated", Synthetic.item(1, "a")),
            Synthetic.event(2003, "turn-item.updated", Synthetic.item(9, "b")), Synthetic.event(2004, "turn-item.updated", Synthetic.item(1, "c")),
            Synthetic.event(2005, "turn-item.updated", Synthetic.item(500, "d")), Synthetic.event(2006, "thread.metadata-updated", Synthetic.thread("New")),
        )
        assertEquals(before + 1, rig.told.size)
        val change = rig.told.last().second
        assertEquals(listOf(0, 8), change.replacedRows.toList())
        assertEquals(listOf(RowSplice(300, 0, 1)), change.splices)
        assertTrue(change.thread)
        assertEquals(listOf("message-1"), change.records.map { it.id })
    }

    @Test
    fun `changes add up for a reader that missed some`() {
        val a = ThreadChange(false, false, intArrayOf(3, 60, 70), emptyList(), emptySet())
        val b = ThreadChange(false, true, intArrayOf(3, 5), listOf(RowSplice(60, 1, 4)), emptySet())
        val sum = a + b
        assertEquals(listOf(3, 5, 73), sum.replacedRows.toList())
        assertEquals(listOf(RowSplice(60, 1, 4)), sum.splices)
        assertTrue(sum.thread && !sum.everything)
        assertTrue((sum + ThreadChange.EVERYTHING).everything)
        assertSame(a, a + ThreadChange.EMPTY)
        assertTrue(ThreadChange.EMPTY.isEmpty && !a.isEmpty)
    }

    @Test
    fun `the list does what a copied list does and shares its blocks`() {
        val random = Random(7)
        var model = List(0) { "" }
        var list = Chunked.empty<String>()
        repeat(4_000) { step ->
            val element = "e$step"
            val before = list
            when (random.nextInt(if (model.size > 300) 6 else 5)) {
                0, 1 -> { model = model + element; list += element }
                2 -> if (model.isNotEmpty()) random.nextInt(model.size).let { at -> model = model.toMutableList().also { it[at] = element }; list = list.with(at, element) }
                3 -> random.nextInt(model.size + 1).let { at -> model = model.toMutableList().also { it.add(at, element) }; list = list.inserted(at, element) }
                else -> if (model.isNotEmpty()) random.nextInt(model.size).let { at -> model = model.toMutableList().also { it.removeAt(at) }; list = list.removed(at) }
            }
            if (step % 7 == 0) assertEquals(model, list.toList())
            assertEquals(model.size, list.size)
            val first = model.indices.firstOrNull { it >= before.size || before[it] !== list[it] } ?: minOf(before.size, list.size)
            assertEquals(minOf(first, before.size, list.size), list.firstDifference(before))
        }
        assertEquals(Chunked.of(model).toList(), list.toList())
        assertFalse(Chunked.of(model) == list, "equal to itself only")
        assertTrue(list == list.let { it })
    }

    @Test
    fun `the index finds what a search finds, whatever moved`() {
        val random = Random(11)
        val index = IdIndex<String> { it }
        var list = Chunked.of(List(200) { "e$it" })
        var next = 200
        repeat(3_000) {
            when (random.nextInt(6)) {
                0 -> "e${next++}".let { index.appended(it, list.size); list += it }
                1 -> "e${next++}".let { id -> val at = random.nextInt(list.size + 1); index.inserted(id, at); list = list.inserted(at, id) }
                2 -> if (list.size > 100) list[random.nextInt(list.size)].let { id -> list = list.removed(list.indexOf(id)); index.removed(id) }
                else -> "e${random.nextInt(next)}".let { assertEquals(list.indexOf(it), index.find(list, it), it) }
            }
        }
        assertFalse(index.find(list, "nothing") >= 0)
    }
}
