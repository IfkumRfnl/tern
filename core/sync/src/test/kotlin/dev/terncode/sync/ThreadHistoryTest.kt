package dev.terncode.sync

import dev.terncode.protocol.decode.direct.DirectDecoder
import dev.terncode.sync.Synthetic.SYNCHRONIZED
import dev.terncode.sync.Synthetic.THREAD
import dev.terncode.sync.Synthetic.item
import dev.terncode.sync.Synthetic.run
import dev.terncode.sync.Synthetic.send
import dev.terncode.sync.Synthetic.snapshot
import dev.terncode.sync.thread.HistoryResult
import dev.terncode.sync.thread.ThreadSession
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** What a session loads besides its stream: older pages, and the truth about work after Stop. */
class ThreadHistoryTest {
    private val clock = FakeClock()
    private val transport = FakeTransport()
    private val http = FakeHttp()
    private val store = FakeStore()
    private val done = run(status = "completed")
    private val sink get() = transport.threadSinks.last()
    private val paged = ""","historyCursor":"c1","hasMoreHistory":true,"latestLocalTurnOrdinal":3"""

    private fun session() = ThreadSession(THREAD, SyncPorts(transport, http, store, clock)) { _, _ -> }.also { it.open() }

    @Test
    fun `history goes back to the start of a turn and stops there`() {
        val s = session()
        s.connected(true)
        sink.send(snapshot(history = paged) { item(it + 10) }.replace("\"sourceItemId\":\"item-", "\"sourceItemId\":\"item-1"), SYNCHRONIZED)
        http.pages += page(listOf(9, 10), "c2")
        http.pages += page(listOf(7, 8), "c3", first = "user_message")
        http.pages += page(listOf(5, 6), "c4")
        var result: HistoryResult? = null
        s.loadEarlier { result = it }
        assertEquals(HistoryResult.Loaded, result)
        assertEquals(listOf("c1", "c2"), http.historyCalls.map { it.cursor })
        assertEquals("c3", s.state.history.historyCursor)
        assertFalse(s.state.history.loading)
        assertTrue(s.state.history.expanded)
        assertEquals(listOf("item-7", "item-8", "item-9", "item-10"), s.state.data!!.rows.take(4).map { it.sourceItemId })
        http.pages.clear()
        s.loadEarlier { result = it }
        assertEquals("no page", s.state.history.error)
        clock.advance(60_000)
        assertTrue(store.saves.isEmpty(), "an extended timeline is not kept")
    }

    private fun page(ordinals: List<Int>, next: String?, first: String = "assistant_message"): String {
        val rows = ordinals.mapIndexed { i, n -> """{"position":$i,"visibility":"local","sourceThreadId":"$THREAD","sourceItemId":"item-$n","item":${item(n, type = if (i == 0) first else "assistant_message")}}""" }
        return """{"snapshotSequence":1,"items":[${rows.joinToString(",")}],"nextCursor":${next?.let { "\"$it\"" }},"hasMoreHistory":${next != null}}"""
    }

    @Test
    fun `a page for a cursor that is gone changes nothing`() {
        val s = session()
        s.connected(true)
        sink.send(snapshot(history = paged), SYNCHRONIZED)
        val late = object : FakeHttp() {
            var answer: ((HistoryLoad) -> Unit)? = null

            override fun history(request: HistoryRequest, done: (HistoryLoad) -> Unit) { answer = done }
        }
        val t = ThreadSession(THREAD, SyncPorts(transport, late, FakeStore(), clock)) { _, _ -> }
        t.open()
        t.connected(true)
        sink.send(snapshot(history = paged), SYNCHRONIZED)
        val results = ArrayList<HistoryResult>()
        t.loadEarlier { results += it }
        t.loadEarlier { results += it }
        assertEquals(listOf<HistoryResult>(HistoryResult.Busy), results)
        sink.send(snapshot(sequence = 300, history = paged.replace("c1", "other")))
        val before = t.state.data
        late.answer!!(HistoryLoad.Page(DirectDecoder.historyPage(page(listOf(1), null, "user_message"))))
        assertEquals(HistoryResult.Nothing, results.last())
        assertSame(before, t.state.data)
    }

    @Test
    fun `after Stop the server is asked about work that still looks active`() {
        val s = session()
        s.connected(true)
        sink.send(snapshot(runs = done, items = 6) { n -> if (n >= 3) item(n, type = "command_execution", status = "running", extra = ""","input":"ls"""") else item(n) }, SYNCHRONIZED)
        clock.advance(500)
        transport.turnItem = { id ->
            if (id == "item-4") null
            else DirectDecoder.turnItem(item(id.removePrefix("item-").toInt(), type = "command_execution", status = if (id == "item-3") "running" else "completed", extra = ""","input":"ls""""))
        }
        s.reconcilePendingWork()
        assertEquals(listOf("Running", "Running", "Completed", "Completed"), s.state.data!!.rows.drop(2).map { it.item.status.name })
        assertSame(s.state.data!!.items[5], s.state.data!!.rows[5].item)
        clock.advance(20_000)
        assertEquals(2, store.saves.size)
    }
}
