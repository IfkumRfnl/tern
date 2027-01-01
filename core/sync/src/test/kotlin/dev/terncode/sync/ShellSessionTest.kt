package dev.terncode.sync

import dev.terncode.protocol.decode.direct.DirectDecoder
import dev.terncode.sync.shell.CachedShell
import dev.terncode.sync.shell.ShellChange
import dev.terncode.sync.shell.ShellIdentity
import dev.terncode.sync.shell.ShellInput
import dev.terncode.sync.shell.ShellOrigin
import dev.terncode.sync.shell.ShellSession
import dev.terncode.sync.shell.ShellState
import dev.terncode.sync.shell.ShellStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Loading, resuming and keeping of the inbox (`shell.ts` at 58a4e59). */
class ShellSessionTest {
    private val clock = FakeClock()
    private val transport = FakeTransport()
    private val http = FakeHttp()
    private val store = FakeStore()
    private val told = ArrayList<Pair<ShellState, ShellChange>>()
    private val identity = ShellIdentity("1.0.0", "7", omitIdleSubagents = true, omitOlderSettled = true)
    private val s = ShellSession(SyncPorts(transport, http, store, clock)) { state, change -> told += state to change }

    private val request get() = transport.shellRequests.last()
    private val sink get() = transport.shellSinks.last()

    private fun row(id: String, title: String = "Title $id") = """{"id":"$id","projectId":"p","title":"$title","status":"idle","updatedAt":"2026-06-20T00:00:00.000Z"}"""

    private fun rows(sequence: Long, count: Int) =
        """{"schemaVersion":2,"snapshotSequence":$sequence,"threads":[${(1..count).joinToString(",") { row("t$it") }}],"archivedThreads":[],"projects":[{"id":"p","title":"P","workspaceRoot":"/p"}]}"""

    private fun updated(sequence: Long, row: String, location: String = "active") = """{"kind":"thread.updated","sequence":$sequence,"location":"$location","thread":$row}"""

    private fun send(vararg values: String) = sink.received(values.map(ShellInput::decode))

    private fun load(sequence: Long, count: Int = 3) = ShellLoad.Present(checkNotNull(DirectDecoder.shellSnapshot(rows(sequence, count).dropLast(1) + ""","projectIdentities":"ids"}""")))

    private fun cache(at: Long, of: ShellIdentity? = identity) {
        store.shell = CachedShell.decode(CachedShell.decode(rows(50, 3), null).encode(), of?.let { ShellOrigin(it, at) })
    }

    @Test
    fun `without a cache the rows come over HTTP and the stream goes on from there`() {
        http.shell = load(60)
        s.open()
        s.connected(identity)
        assertEquals(ShellRequest(omitIdleSubagents = true, omitOlderSettled = true, resumeFrom = null), http.shellCalls.single())
        assertEquals(ShellSubscription(60, httpSnapshotFallback = false, "ids", omitIdleSubagents = true, omitOlderSettled = true), request)
        assertEquals(ShellStatus.Synchronizing, s.state.status)
        assertEquals(3, s.state.data!!.threads.size)
        send("""{"kind":"synchronized"}""")
        assertEquals(ShellStatus.Live, s.state.status)
    }

    @Test
    fun `without HTTP the socket sends everything`() {
        s.open()
        s.connected(identity)
        assertNull(request.afterSequence)
        send("""{"kind":"snapshot","snapshot":${rows(5, 2)}}""", """{"kind":"synchronized"}""")
        assertEquals(5, s.cursor)
    }

    @Test
    fun `recent rows of the same server resume and may be refused`() {
        cache(at = clock.now - 1000)
        s.open()
        assertEquals(3, s.state.data!!.threads.size)
        s.connected(identity)
        assertTrue(http.shellCalls.isEmpty())
        assertEquals(50L, request.afterSequence)
        assertTrue(request.httpSnapshotFallback)
        http.shell = load(70, 4)
        send("""{"kind":"snapshot-required"}""")
        assertEquals(3, told.map { it.first }.last { it.data?.sequence == 50L }.data!!.threads.size, "the rows stay until new ones are there")
        assertEquals(70L, request.afterSequence)
        assertFalse(request.httpSnapshotFallback)
        assertEquals(4, s.state.data!!.threads.size)
    }

    /** T3 #49735 (shell.ts at 4b9f2a628): a resumed replay that filtered events out says how far it went. */
    @Test
    fun `a resumed replay moves the cursor to where the server says it went, a snapshot of the socket does not`() {
        cache(at = clock.now - 1000)
        s.open()
        s.connected(identity)
        assertEquals(50L, request.afterSequence)
        send(updated(52, row("t1", "New")), """{"kind":"synchronized","throughSequence":58}""")
        assertEquals(58L, s.cursor)
        assertEquals("New", s.state.data!!.threads.first { it.id == "t1" }.title)
        send(updated(59, row("t2", "Later")))
        assertEquals(59L, s.cursor, "what follows the replay is applied")
        // A replay the socket answered with a snapshot of its own may not be moved past it.
        s.resubscribe()
        send("""{"kind":"snapshot","snapshot":${rows(60, 2)}}""", """{"kind":"synchronized","throughSequence":90}""")
        assertEquals(60L, s.cursor)
    }

    @Test
    fun `old rows or another server's are loaded anew`() {
        for (case in listOf(clock.now - 13 * 3_600_000L to identity, clock.now - 1 to identity.copy(serverVersion = "0.9"), clock.now + 5 to identity, clock.now - 1 to null)) {
            cache(case.first, case.second)
            val fresh = FakeTransport()
            val web = FakeHttp().also { it.shell = load(80) }
            val session = ShellSession(SyncPorts(fresh, web, store, clock)) { _, _ -> }
            session.open()
            session.connected(identity)
            assertEquals(1, web.shellCalls.size, "$case")
            assertNull(web.shellCalls.single().resumeFrom)
            assertEquals(80L, fresh.shellRequests.single().afterSequence)
        }
    }

    @Test
    fun `rows asked for before the socket is open are used by the subscription`() {
        http.shell = load(60)
        s.open()
        s.prepared(identity)
        assertEquals(3, s.state.data!!.threads.size)
        assertEquals(ShellStatus.Synchronizing, s.state.status, "not confirmed by a socket")
        s.connected(identity)
        assertEquals(1, http.shellCalls.size)
        assertEquals(60L, request.afterSequence)
        assertEquals("ids", request.knownProjectIdentities)
    }

    @Test
    fun `an early answer for another configuration is not used`() {
        http.shell = load(60)
        s.open()
        s.prepared(identity)
        s.connected(identity.copy(omitOlderSettled = false))
        assertEquals(2, http.shellCalls.size)
    }

    @Test
    fun `an early request that hangs does not hold up rows that turn out to resume`() {
        cache(at = clock.now - 1000)
        val web = object : FakeHttp() {
            var answer: ((ShellLoad) -> Unit)? = null

            override fun shell(request: ShellRequest, done: (ShellLoad) -> Unit): Cancellable {
                answer = done
                return Cancellable { }
            }
        }
        val session = ShellSession(SyncPorts(transport, web, store, clock)) { _, _ -> }
        session.prepared(identity)
        // The cache was slower than the machine.
        session.open()
        session.connected(identity)
        assertTrue(transport.shellRequests.isEmpty())
        clock.advance(30)
        assertEquals(50L, request.afterSequence)
        web.answer!!(load(90, 9))
        assertEquals(3, session.state.data!!.threads.size, "a late answer applies nothing")
    }

    @Test
    fun `unchanged rows keep their objects over updates and snapshots`() {
        s.open()
        s.connected(identity)
        send("""{"kind":"snapshot","snapshot":${rows(5, 100)}}""", """{"kind":"synchronized"}""")
        val before = s.state.data!!
        val count = told.size
        send(updated(6, row("t50")))
        assertSame(before.threads, s.state.data!!.threads, "the same row again")
        assertEquals(6, s.cursor)
        assertTrue(told.drop(count).single().second.isEmpty)
        send(updated(7, row("t50", "New")))
        for (i in before.threads.indices) if (i != 49) assertSame(before.threads[i], s.state.data!!.threads[i])
        assertEquals(setOf("t50"), told.last().second.threads)
        val mid = s.state.data!!
        send("""{"kind":"snapshot","snapshot":${rows(20, 100)}}""")
        for (i in before.threads.indices) if (i != 49) assertSame(mid.threads[i], s.state.data!!.threads[i])
        assertSame(mid.projects, s.state.data!!.projects)
        send(updated(21, row("t1"), location = "archived"), """{"kind":"thread.removed","sequence":22,"location":"active","threadId":"t2"}""")
        assertEquals(98, s.state.data!!.threads.size)
        assertEquals(mapOf("t2" to 22L), s.state.removedAt)
    }

    @Test
    fun `an unknown kind is passed over and counted`() {
        s.open()
        s.connected(identity)
        send("""{"kind":"snapshot","snapshot":${rows(5, 2)}}""", """{"kind":"thread.levitated","sequence":99}""")
        assertEquals(1, s.unknownValues)
        assertEquals(5, s.cursor)
    }

    @Test
    fun `rows are written half a second after they came, not again for a cursor that moved alone`() {
        s.open()
        s.connected(identity)
        send("""{"kind":"snapshot","snapshot":${rows(5, 2)}}""", """{"kind":"synchronized"}""")
        clock.advance(499)
        assertEquals(0, store.shellSaves)
        clock.advance(1)
        assertEquals(1, store.shellSaves)
        assertEquals(identity, store.shell!!.origin!!.identity)
        send(updated(6, row("t1")))
        clock.advance(60_000)
        assertEquals(1, store.shellSaves)
        send(updated(7, row("t1", "Changed")))
        s.disconnected()
        assertEquals(2, store.shellSaves)
        assertEquals("Changed", CachedShell.decode(store.shell!!.encode(), null).data.threads.first().title)
        assertEquals(ShellStatus.Cached, s.state.status)
    }

    @Test
    fun `a stream that fails is opened again with growing pauses`() {
        http.shell = load(60)
        s.open()
        s.connected(identity)
        sink.failed(StreamFailure.Defect)
        assertEquals(ShellStatus.Cached, s.state.status)
        clock.advance(250)
        assertEquals(2, transport.shellRequests.size)
        sink.failed(StreamFailure.Defect)
        clock.advance(250)
        assertEquals(2, transport.shellRequests.size)
        clock.advance(250)
        assertEquals(3, transport.shellRequests.size)
    }

    /** T3 `armSyncWatchdog` (shell.ts at 2fe9f932): a stream that never says it is synchronized is loaded anew after 30 s. */
    @Test
    fun `a subscription that never synchronizes is loaded anew after thirty seconds`() {
        cache(at = clock.now - 1000)
        s.open()
        s.connected(identity)
        assertEquals(50L, request.afterSequence, "it resumes")
        clock.advance(29_999)
        assertEquals(1, transport.shellRequests.size)
        http.shell = load(70)
        clock.advance(1)
        assertEquals(ShellStatus.Cached, s.state.status)
        assertEquals("Could not synchronize environment data.", s.state.error)
        clock.advance(250)
        assertEquals(1, http.shellCalls.size, "its rows are not resumed again: they are loaded")
        assertEquals(70L, request.afterSequence)
        send("""{"kind":"synchronized"}""")
        assertEquals(ShellStatus.Live, s.state.status)
        clock.advance(60_000)
        assertEquals(2, transport.shellRequests.size, "a synchronized stream is left alone")
    }
}
