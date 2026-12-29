package dev.terncode.sync

import dev.terncode.protocol.model.EventPayload
import dev.terncode.sync.Synthetic.SYNCHRONIZED
import dev.terncode.sync.Synthetic.THREAD
import dev.terncode.sync.Synthetic.event
import dev.terncode.sync.Synthetic.item
import dev.terncode.sync.Synthetic.message
import dev.terncode.sync.Synthetic.run
import dev.terncode.sync.Synthetic.send
import dev.terncode.sync.Synthetic.snapshot
import dev.terncode.sync.thread.CachedThread
import dev.terncode.sync.thread.LookUp
import dev.terncode.sync.thread.ThreadInput
import dev.terncode.sync.thread.ThreadResume
import dev.terncode.sync.thread.ThreadSession
import dev.terncode.sync.thread.ThreadStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A thread session when something in it, around it or after it goes wrong. */
class ThreadSafetyTest {
    private val clock = FakeClock()
    private val transport = FakeTransport()
    private val http = FakeHttp()
    private val store = FakeStore()
    private val problems = ArrayList<String>()
    private val done = run(status = "completed")

    private fun session(store: SyncStore = this.store, resume: ThreadResume? = null, told: () -> Unit = {}) =
        ThreadSession(THREAD, SyncPorts(transport, http, store, clock, { what, _ -> problems += what })) { _, _ -> told() }.also { it.open(resume) }

    private fun live(told: () -> Unit = {}) = session(told = told).also {
        it.connected(true)
        sink.send(snapshot(runs = done), SYNCHRONIZED)
    }

    private val sink get() = transport.threadSinks.last()
    private val request get() = transport.threadRequests.last()

    /** Whatever applies it falls over: its record is not there. */
    private fun poison(sequence: Long): ThreadInput {
        val value = ThreadInput.decode(event(sequence, "message.updated", message(1))) as ThreadInput.Event
        EventPayload.OfMessage::class.java.getDeclaredField("message").apply { isAccessible = true }.set(value.event.payload, null)
        return value
    }

    @Test
    fun `a value that cannot be applied takes nothing of its batch with it, and a snapshot is asked for`() {
        val s = live()
        val before = s.state.data
        sink.received(listOf(ThreadInput.decode(event(101, "turn-item.updated", item(2, "Half"))), poison(102), ThreadInput.decode(event(103, "turn-item.updated", item(9)))))
        assertSame(before, s.state.data)
        assertEquals(100, s.cursor)
        assertEquals(listOf("apply a value"), problems)
        val resume = checkNotNull(s.close())
        assertEquals(100, store.saves.last().sequence)
        assertEquals("Text 2", CanonicalView.thread(s.state).substringAfter("\"id\":\"item-2\"").substringAfter("\"text\":\"").substringBefore('"'))
        session(resume = resume).connected(true)
        assertEquals(100L, request.afterSequence, "the event is asked for again")
    }

    @Test
    fun `after a value that cannot be applied the session goes on from a snapshot`() {
        val changes = ArrayList<Boolean>()
        val s = live()
        sink.received(listOf(poison(101)))
        assertNotNull(s.state.error)
        clock.advance(250)
        assertNull(request.afterSequence)
        sink.send(snapshot(sequence = 105, runs = done, items = 5), SYNCHRONIZED)
        assertEquals(5, s.state.data!!.rows.size)
        assertEquals(105, s.cursor)
        assertTrue(changes.isEmpty())
    }

    @Test
    fun `a cut session saves the cursor of what it has`() {
        val s = live()
        clock.advance(500)
        sink.send(event(101, "run.updated", run()), event(102, "turn-item.updated", item(2, "x")))
        sink.received(listOf(poison(103)))
        s.close()
        val kept = CachedThread.decode(store.threads.getValue(THREAD))
        assertEquals(102, kept.sequence)
        assertEquals("x", (kept.data.items[1] as dev.terncode.protocol.model.AssistantMessageItem).text)
    }

    @Test
    fun `more than a server replays is not held for ever`() {
        val s = session()
        s.connected(true)
        sink.send(snapshot(runs = done))
        val value = ThreadInput.decode(event(101, "turn-item.updated", item(2)))
        repeat(90) { sink.received(List(100) { value }) }
        assertEquals(listOf("apply a value"), problems.distinct())
        assertTrue(problems.size < 3, "$problems")
        clock.advance(300)
        assertNull(request.afterSequence)
        sink.send(snapshot(sequence = 200, runs = done), SYNCHRONIZED)
        assertEquals(200, s.cursor)
    }

    @Test
    fun `a listener and a store that throw are problems of their own`() {
        val broken = object : FakeStore() {
            override fun saveThread(thread: CachedThread, change: dev.terncode.sync.thread.ThreadChange) = error("disk full")

            override fun removeThread(threadId: String) = error("disk full")
        }
        val s = session(broken) { error("the screen fails") }
        s.connected(true)
        sink.send(snapshot(runs = done), SYNCHRONIZED)
        clock.advance(20_000)
        sink.send(event(101, "turn-item.updated", item(2, "x")))
        sink.send(event(102, "thread.deleted", Synthetic.thread()))
        assertEquals(ThreadStatus.Deleted, s.state.status)
        assertNull(s.state.error)
        assertEquals(1, transport.threadRequests.size)
        assertEquals(setOf("tell of a thread", "save a thread", "remove a thread"), problems.toSet())
    }

    @Test
    fun `a listener that leaves while it is told is followed by nothing`() {
        lateinit var s: ThreadSession
        var left = false
        s = ThreadSession(THREAD, SyncPorts(transport, http, store, clock)) { state, _ ->
            if (!left && state.status == ThreadStatus.Synchronizing) {
                left = true
                s.close()
            }
        }
        s.open()
        s.connected(true)
        assertTrue(left)
        assertTrue(transport.threadRequests.isEmpty() && http.threadCalls.isEmpty())
        assertTrue(clock.isIdle)
    }

    @Test
    fun `a thread of which the server only said 404 is not kept as deleted`() {
        http.thread = ThreadLoad.Missing
        val s = session()
        s.connected(false)
        assertEquals(LookUp.Gone, s.lookUp)
        assertNull(s.close(), "it may only not be there yet")
        val deleted = live()
        sink.send(event(101, "thread.deleted", Synthetic.thread()))
        assertEquals(LookUp.Gone, deleted.lookUp)
        assertEquals(ThreadStatus.Deleted, deleted.close()!!.state.status)
    }

    @Test
    fun `whether a deleted thread is back is asked until there is an answer`() {
        val deleted = live()
        sink.send(event(101, "thread.deleted", Synthetic.thread()))
        val s = session(resume = deleted.close())
        s.connected(true)
        assertEquals(1, http.threadCalls.size)
        assertEquals(LookUp.Open, s.lookUp)
        http.thread = ThreadLoad.Missing
        clock.advance(300)
        assertEquals(2, http.threadCalls.size)
        assertEquals(LookUp.Gone, s.lookUp)
        clock.advance(60_000)
        assertEquals(2, http.threadCalls.size)
    }

    @Test
    fun `what was looked up is of one connection`() {
        val s = live()
        assertEquals(LookUp.Synchronized, s.lookUp)
        s.resubscribe()
        assertEquals(LookUp.Open, s.lookUp)
        sink.send(SYNCHRONIZED)
        assertEquals(LookUp.Synchronized, s.lookUp)
        s.disconnected()
        assertEquals(LookUp.Open, s.lookUp)
        s.connected(true)
        assertEquals(LookUp.Open, s.lookUp)
        sink.failed(StreamFailure.Refused("no", authorization = true))
        assertEquals(LookUp.Impossible, s.lookUp)
    }

    @Test
    fun `a refused stream leaves what is shown, and HTTP is only asked whether the thread is there`() {
        val s = live()
        val before = s.state.data
        http.thread = ThreadLoad.Present(ThreadInput.decodeSnapshot(snapshot(sequence = 300, items = 1).replace("\"kind\":\"snapshot\",", "")))
        sink.failed(StreamFailure.Refused("busy"))
        clock.advance(250)
        assertEquals(1, http.threadCalls.size)
        assertSame(before, s.state.data)
        assertEquals(100L, request.afterSequence)
    }

    @Test
    fun `pages and items that come after close end for whoever asked`() {
        val late = object : FakeHttp() {
            var answer: ((HistoryLoad) -> Unit)? = null

            override fun history(request: HistoryRequest, done: (HistoryLoad) -> Unit) { answer = done }
        }
        val s = ThreadSession(THREAD, SyncPorts(transport, late, store, clock)) { _, _ -> }
        s.open()
        s.connected(true)
        sink.send(snapshot(runs = done, history = ""","historyCursor":"c1","hasMoreHistory":true"""), SYNCHRONIZED)
        val results = ArrayList<Any>()
        s.loadEarlier { results += it }
        s.close()
        late.answer!!(HistoryLoad.Failed("late"))
        s.loadEarlier { results += it }
        s.loadWork("item-1") { results += it }
        s.reconcilePendingWork { results += "over" }
        assertEquals(4, results.size)
        assertNull(s.state.history.error)
    }

    @Test
    fun `an item or a cache that comes after close is not shown`() {
        var told = 0
        val asked = ArrayList<(dev.terncode.protocol.model.TurnItem?) -> Unit>()
        val slow = object : FakeTransport() {
            override fun turnItem(threadId: String, itemId: String, done: (dev.terncode.protocol.model.TurnItem?) -> Unit) { asked += done }
        }
        fun command(status: String) = item(1, type = "command_execution", status = status, extra = ""","input":"ls"""")
        val s = ThreadSession(THREAD, SyncPorts(slow, http, store, clock)) { _, _ -> told++ }
        s.open()
        s.connected(true)
        slow.threadSinks.last().send(snapshot(items = 1) { command("running") }, SYNCHRONIZED)
        s.reconcilePendingWork()
        s.close()
        val before = told to store.saves.size
        asked.single()(dev.terncode.protocol.decode.direct.DirectDecoder.turnItem(command("completed")))
        clock.advance(60_000)
        assertEquals(before, told to store.saves.size)

        var answer: ((CachedThread?) -> Unit)? = null
        val late = object : FakeStore() {
            override fun loadThread(threadId: String, done: (CachedThread?) -> Unit) { answer = done }
        }
        val other = ThreadSession(THREAD, SyncPorts(slow, http, late, clock)) { _, _ -> told++ }
        other.open()
        other.close()
        answer!!(null)
        assertEquals(before.first, told)
    }

    @Test
    fun `a cache that was kept with a body missing shows it missing`() {
        val s = session()
        s.connected(true)
        val blank = item(1, "").replace("\"streaming\":false", "\"streaming\":false,\"textOmitted\":true").replace("\"messageId\":\"message-1\"", "\"messageId\":\"later\"")
        sink.send(snapshot(runs = done, items = 1) { blank }.replace("\"id\":\"message-1\"", "\"id\":\"other\""), SYNCHRONIZED)
        sink.send(event(101, "message.updated", message(1, "Too late").replace("message-1", "later")))
        val shown = CanonicalView.thread(s.state)
        s.close()
        val back = session()
        assertEquals(shown.replace("\"sync\":\"live\"", "\"sync\":\"cached\""), CanonicalView.thread(back.state))
    }
}
