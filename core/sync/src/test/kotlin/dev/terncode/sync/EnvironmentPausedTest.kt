package dev.terncode.sync

import dev.terncode.sync.shell.CachedShell
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** T-0104e 4: a process that died while it was being connected to a machine is not brought down by it again and again. */
class EnvironmentPausedTest {
    private val mark = FakeMark()
    private val store = FakeStore()

    /** The process starts, and is told to connect. */
    private fun process() = SessionRig(mark = mark, store = store).started()

    private fun SessionRig.healthy() = apply { socket.onPing = { socket.frames++ } }

    @Test
    fun `it is marked before anything but who is there was asked, and until it has been ready for a minute`() {
        val rig = process()
        assertFalse(mark.isSet, "nobody has answered")
        rig.describe()
        assertTrue(mark.isSet, "before the token goes out")
        rig.authorize()
        rig.socket.events.opened()
        rig.configure()
        assertTrue(mark.isSet)
        rig.healthy().clock.advance(59_999)
        assertTrue(mark.isSet)
        rig.clock.advance(1)
        assertFalse(mark.isSet)
        assertEquals(2, mark.writes)
    }

    @Test
    fun `a process that died meanwhile finds it, and the machine is not connected`() {
        val reaches = listOf<SessionRig.() -> Unit>({ describe() }, { describe(); authorize() }, { opened() }, { ready() }, { ready(); healthy().clock.advance(59_000) })
        for ((i, reach) in reaches.withIndex()) {
            mark.isSet = false
            process().reach()
            val next = process()
            assertEquals(SessionStatus(SessionState.Paused), next.session.status, "$i")
            next.clock.advance(3_600_000)
            next.session.foreground()
            next.session.networkChanged()
            next.session.start()
            assertTrue(next.link.described.isEmpty(), "$i: nothing is asked")
            assertEquals(SessionState.Paused, next.state)
            assertTrue(next.clock.isIdle)
        }
    }

    @Test
    fun `its cached rows are shown`() {
        store.shell = CachedShell.decode("""{"snapshotSequence":40,"threads":[],"projects":[]}""", dev.terncode.sync.shell.ShellOrigin(SessionRig.IDENTITY, 1_000_000))
        mark.isSet = true
        assertEquals(40, process().session.sync.shell.cursor)
    }

    @Test
    fun `the user connects it, and then it goes on by itself`() {
        mark.isSet = true
        val rig = process()
        rig.session.retryNow()
        rig.ready()
        assertEquals(SessionState.Ready, rig.state)
        assertTrue(mark.isSet)
        rig.socket.events.closed()
        assertEquals(SessionState.Backoff, rig.state)
        rig.clock.advance(250)
        assertEquals(SessionState.Resolving, rig.state)
    }

    @Test
    fun `one that dies again stays paused`() {
        mark.isSet = true
        process().session.retryNow()
        assertEquals(SessionState.Paused, process().state, "nobody had answered yet")
        process().apply { session.retryNow() }.opened()
        assertEquals(SessionState.Paused, process().state)
    }

    @Test
    fun `being let go while it is paused changes nothing`() {
        mark.isSet = true
        val rig = process()
        rig.session.stop()
        rig.session.start()
        assertEquals(SessionState.Paused, rig.state)
        rig.session.close()
        assertTrue(mark.isSet)
        assertEquals(SessionState.Paused, process().state)
    }

    @Test
    fun `whatever ends an attempt in an orderly way clears it`() {
        val ends = listOf<SessionRig.() -> Unit>(
            { session.stop() }, { session.close() }, { socket.events.closed() }, { configure("env-2") }, { session.sync.flush() }, { clock.advance(30_000) },
        )
        for ((i, end) in ends.withIndex()) {
            val rig = process()
            rig.opened()
            assertTrue(mark.isSet, "$i")
            rig.end()
            assertFalse(mark.isSet, "$i")
            assertEquals(SessionState.Resolving, process().state, "$i")
        }
    }

    @Test
    fun `an offline phone writes nothing`() {
        val rig = process()
        repeat(50) { rig.clock.advance(20_000) }
        assertEquals(0, mark.writes)
        assertEquals(SessionState.Resolving, process().state)
    }

    @Test
    fun `an app in the background is not marked, and is again when it comes back in its first minute`() {
        val rig = process()
        rig.ready()
        rig.healthy().clock.advance(10_000)
        rig.session.sync.flush()
        assertFalse(mark.isSet, "the system may end it")
        rig.session.foreground()
        assertTrue(mark.isSet)
        rig.clock.advance(50_000)
        assertFalse(mark.isSet)
        rig.session.foreground()
        assertFalse(mark.isSet, "it was well for a minute")
        rig.socket.events.closed()
        rig.clock.advance(250)
        rig.ready()
        assertTrue(mark.isSet, "another attempt")
    }

    @Test
    fun `a mark that cannot be read or written does not keep it from connecting`() {
        mark.isBroken = true
        val rig = process()
        rig.ready()
        assertEquals(SessionState.Ready, rig.state)
        rig.session.stop()
        assertEquals(SessionState.Idle, rig.state)
    }

    @Test
    fun `nobody is shown a paused machine as blocked or lost`() {
        mark.isSet = true
        assertEquals(listOf(SessionStatus(SessionState.Paused)), process().told)
    }
}
