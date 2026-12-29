package dev.terncode.sync

import dev.terncode.sync.Synthetic.SYNCHRONIZED
import dev.terncode.sync.Synthetic.THREAD
import dev.terncode.sync.Synthetic.event
import dev.terncode.sync.Synthetic.item
import dev.terncode.sync.Synthetic.run
import dev.terncode.sync.Synthetic.send
import dev.terncode.sync.Synthetic.snapshot
import dev.terncode.sync.thread.CachedThread
import dev.terncode.sync.thread.ThreadInput
import dev.terncode.sync.thread.ThreadResume
import dev.terncode.sync.thread.ThreadSession
import dev.terncode.sync.thread.ThreadState
import dev.terncode.sync.thread.ThreadStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** When a session resumes, when it asks for a snapshot, what it keeps. The rules are `threads.ts`; line numbers at 58a4e59. */
class ThreadSessionTest {
    private val clock = FakeClock()
    private val transport = FakeTransport()
    private val http = FakeHttp()
    private val store = FakeStore()
    private val states = ArrayList<ThreadState>()
    private val done = run(status = "completed")

    private fun session(resume: ThreadResume? = null) = ThreadSession(THREAD, SyncPorts(transport, http, store, clock)) { state, _ -> states += state }.also { it.open(resume) }

    private fun cached(text: String) {
        store.threads[THREAD] = ThreadInput.decodeSnapshot(text.replace("\"kind\":\"snapshot\",", "")).let { CachedThread.decode(text.replace("\"kind\":\"snapshot\",", "")) }.encode()
    }

    private val sink get() = transport.threadSinks.last()
    private val request get() = transport.threadRequests.last()
    private val paged = ""","historyCursor":"c1","hasMoreHistory":true,"latestLocalTurnOrdinal":3"""

    @Test
    fun `a cold open asks the socket once, then HTTP`() {
        val s = session()
        s.connected(true)
        assertEquals(ThreadSubscription(THREAD, null, true), request)
        assertTrue(http.threadCalls.isEmpty())
        s.connected(true)
        assertEquals(listOf(THREAD), http.threadCalls)
        assertEquals(2, transport.threadRequests.size)
    }

    @Test
    fun `a cold open asks HTTP first when the server does not page over the socket`() {
        http.thread = ThreadLoad.Present(ThreadInput.decodeSnapshot(snapshot(sequence = 40, history = paged).replace("\"kind\":\"snapshot\",", "")))
        val s = session()
        s.connected(false)
        assertEquals(40L, request.afterSequence)
        assertEquals(ThreadStatus.Synchronizing, s.state.status)
        assertEquals(3, s.state.data!!.rows.size)
        assertEquals("c1", s.state.history.historyCursor)
        sink.send(SYNCHRONIZED)
        assertEquals(ThreadStatus.Live, s.state.status)
    }

    @Test
    fun `a thread that is not there is asked for again, with growing pauses`() {
        http.thread = ThreadLoad.Missing
        val s = session()
        s.connected(false)
        assertEquals(ThreadStatus.Deleted, s.state.status)
        assertEquals(1, http.threadCalls.size)
        clock.advance(250)
        assertEquals(2, http.threadCalls.size)
        clock.advance(499)
        assertEquals(2, http.threadCalls.size)
        http.thread = ThreadLoad.Present(ThreadInput.decodeSnapshot(snapshot().replace("\"kind\":\"snapshot\",", "")))
        clock.advance(1)
        assertEquals(3, s.state.data!!.rows.size)
        assertEquals(1, transport.threadRequests.size)
    }

    @Test
    fun `a cached thread is shown and resumes`() {
        cached(snapshot(sequence = 77, runs = done, history = paged))
        val s = session()
        assertEquals(ThreadStatus.Cached, s.state.status)
        assertEquals(3, s.state.data!!.rows.size)
        assertEquals("c1", s.state.history.historyCursor)
        assertEquals(3L, s.state.history.latestLocalTurnOrdinal)
        s.connected(true)
        assertEquals(77L, request.afterSequence)
        assertEquals(ThreadStatus.Synchronizing, s.state.status)
        sink.send(event(78, "turn-item.updated", item(2, "New")))
        assertEquals(77, s.cursor)
        sink.send(SYNCHRONIZED)
        assertEquals(78, s.cursor)
        assertEquals(ThreadStatus.Live, s.state.status)
    }

    @Test
    fun `a cached subagent that is still active forces a snapshot until one came`() {
        cached(snapshot(runs = done, more = ""","subagents":[{"id":"sub-1","threadId":"$THREAD","status":"running","prompt":"p"}]"""))
        val s = session()
        s.connected(true)
        assertNull(request.afterSequence)
        s.connected(true)
        assertNull(request.afterSequence)
        sink.send(snapshot(sequence = 90), SYNCHRONIZED)
        s.connected(true)
        assertEquals(90L, request.afterSequence)
    }

    @Test
    fun `a cache without the card of a pending question is not used`() {
        val asked = ""","runtimeRequests":[{"id":"request-1","kind":"user_input","status":"pending"}]"""
        cached(snapshot(runs = done, more = asked))
        val without = session()
        assertNull(without.state.data)
        val card = item(4, type = "user_input_request", extra = ""","requestId":"request-1","questions":[]""")
        cached(snapshot(runs = done, more = asked, items = 4) { if (it == 4) card else item(it) })
        assertNotNull(session().state.data)
    }

    @Test
    fun `a replay that cannot be read is followed by a snapshot at once, a second failure waits`() {
        cached(snapshot(sequence = 50, runs = done))
        val s = session()
        s.connected(true)
        assertEquals(50L, request.afterSequence)
        sink.failed(StreamFailure.Defect)
        assertEquals(2, transport.threadRequests.size)
        assertNull(request.afterSequence)
        sink.failed(StreamFailure.Defect)
        assertEquals(2, transport.threadRequests.size)
        assertEquals(ThreadStatus.Cached, s.state.status)
        assertNotNull(s.state.error)
        clock.advance(250)
        assertEquals(3, transport.threadRequests.size)
        assertNull(request.afterSequence)
        sink.send(snapshot(sequence = 60), SYNCHRONIZED)
        assertEquals(60, s.cursor)
    }

    @Test
    fun `a refusal shows its text and is repeated, one about authorization is not`() {
        val s = session()
        s.connected(true)
        sink.send(snapshot(), SYNCHRONIZED)
        sink.failed(StreamFailure.Refused("no room"))
        assertEquals("no room", s.state.error)
        assertEquals(ThreadStatus.Cached, s.state.status)
        clock.advance(250)
        assertEquals(100L, request.afterSequence)
        sink.send(event(101, "turn-item.updated", item(2)), SYNCHRONIZED)
        assertNull(s.state.error)
        val count = transport.threadRequests.size
        sink.failed(StreamFailure.Refused("signed out", authorization = true))
        clock.advance(120_000)
        assertEquals(count, transport.threadRequests.size)
    }

    @Test
    fun `values of an ended stream do nothing, and it is cancelled`() {
        val s = session()
        s.connected(true)
        val old = sink
        s.disconnected()
        assertEquals(1, transport.cancelled)
        assertEquals(ThreadStatus.Empty, s.state.status)
        old.send(snapshot(), SYNCHRONIZED)
        old.failed(StreamFailure.Defect)
        assertNull(s.state.data)
        assertTrue(clock.isIdle)
    }

    @Test
    fun `an active thread is not kept, a settled one is, half a second later`() {
        val s = session()
        s.connected(true)
        sink.send(snapshot(history = paged), SYNCHRONIZED)
        clock.advance(60_000)
        assertTrue(store.saves.isEmpty())
        sink.send(event(101, "run.updated", done))
        clock.advance(499)
        assertTrue(store.saves.isEmpty())
        clock.advance(1)
        assertEquals(101L, store.saves.single().sequence)
        sink.send(event(102, "turn-item.updated", item(2, "x")))
        clock.advance(9_000)
        assertEquals(1, store.saves.size)
        clock.advance(1_000)
        assertEquals(102L, store.saves.last().sequence)
        clock.advance(60_000)
        assertEquals(2, store.saves.size)
        val back = CachedThread.decode(store.threads.getValue(THREAD))
        assertEquals(102, back.sequence)
        assertEquals("c1", back.history.historyCursor)
    }

    @Test
    fun `leaving writes what is there, even an active thread, and coming back is instant`() {
        val s = session()
        s.connected(true)
        sink.send(snapshot(history = paged), SYNCHRONIZED)
        val resume = s.close()
        assertEquals(1, store.saves.size)
        assertTrue(clock.isIdle)
        val again = session(resume)
        assertSame(checkNotNull(resume).state.data, again.state.data)
        assertEquals(ThreadStatus.Live, again.state.status)
        again.connected(true)
        assertEquals(ThreadStatus.Live, again.state.status, "a warm resume keeps its status until it learns it is behind")
        assertEquals(100L, request.afterSequence)
        sink.send(event(101, "turn-item.updated", item(2)))
        assertEquals(ThreadStatus.Synchronizing, again.state.status)
        sink.send(SYNCHRONIZED)
        assertEquals(ThreadStatus.Live, again.state.status)
    }

    @Test
    fun `what is kept reads back the same`() {
        val s = session()
        s.connected(true)
        sink.send(snapshot(items = 40, history = paged), SYNCHRONIZED)
        val data = s.state.data!!
        s.close()
        val back = CachedThread.decode(store.threads.getValue(THREAD))
        assertEquals(CanonicalView.thread(ThreadState(data, ThreadStatus.Live)), CanonicalView.thread(ThreadState(back.data, ThreadStatus.Live)))
    }

    @Test
    fun `a deleted thread leaves the store and is not subscribed again`() {
        val s = session()
        s.connected(true)
        sink.send(snapshot(runs = done), SYNCHRONIZED)
        clock.advance(500)
        assertTrue(THREAD in store.threads)
        sink.send(event(101, "thread.deleted", Synthetic.thread()))
        assertEquals(ThreadStatus.Deleted, s.state.status)
        assertFalse(THREAD in store.threads)
        val count = transport.threadRequests.size
        s.connected(true)
        assertEquals(count, transport.threadRequests.size)
        val resume = s.close()
        clock.advance(60_000)
        assertFalse(THREAD in store.threads)
        // Coming back asks HTTP once: an import can bring a thread back under its id.
        http.thread = ThreadLoad.Missing
        session(resume).connected(true)
        assertEquals(1, http.threadCalls.size)
        assertEquals(count, transport.threadRequests.size)
    }

    @Test
    fun `what an attempt held is not there in the next one`() {
        val s = session()
        s.connected(true)
        sink.send(snapshot(), SYNCHRONIZED)
        s.connected(true)
        sink.send(event(101, "thread.metadata-updated", Synthetic.thread("Held")))
        s.connected(true)
        sink.send(SYNCHRONIZED)
        assertEquals(100, s.cursor)
        assertEquals("Title", s.state.data!!.thread.title)
        sink.send(event(101, "thread.metadata-updated", Synthetic.thread("A")), event(101, "thread.metadata-updated", Synthetic.thread("B")))
        assertEquals("A", s.state.data!!.thread.title)
    }

    @Test
    fun `one event that cannot be read is not a newer protocol`() {
        val transport = FakeTransport()
        val session = dev.terncode.sync.thread.ThreadSession(Synthetic.THREAD, SyncPorts(transport, FakeHttp(), FakeStore(), FakeClock())) { _, _ -> }
        session.open()
        session.connected(true)
        transport.threadSinks.last().received(listOf(Synthetic.snapshot(), Synthetic.SYNCHRONIZED).map(dev.terncode.sync.thread.ThreadInput::decode))
        transport.threadSinks.last().failed(StreamFailure.Unreadable)
        assertTrue(session.state.error != null && "newer" !in session.state.error!!)
    }
}
