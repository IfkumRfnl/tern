package dev.terncode.sync

import dev.terncode.sync.SessionRig.Companion.ENV
import dev.terncode.sync.SessionRig.Companion.LAN
import dev.terncode.sync.SessionRig.Companion.PUBLIC
import dev.terncode.sync.SessionRig.Companion.TAILNET
import dev.terncode.sync.SessionState.Authorizing
import dev.terncode.sync.SessionState.Backoff
import dev.terncode.sync.SessionState.Blocked
import dev.terncode.sync.SessionState.ConfigSync
import dev.terncode.sync.SessionState.Idle
import dev.terncode.sync.SessionState.Opening
import dev.terncode.sync.SessionState.Ready
import dev.terncode.sync.SessionState.Resolving
import dev.terncode.sync.shell.CachedShell
import dev.terncode.sync.shell.ShellOrigin
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** PLAN.md 4.3 "Environment session states": getting in. What happens after it: EnvironmentSessionLossTest. */
class EnvironmentSessionTest {
    @Test
    fun `the states, one after the other, and the rows are subscribed once, before the configuration is there`() {
        val rig = SessionRig().started()
        assertEquals(Resolving, rig.state)
        rig.describe()
        assertEquals(SessionStatus(Authorizing, LAN), rig.session.status)
        assertEquals(LAN, rig.link.used)
        rig.authorize()
        assertEquals(Opening, rig.state)
        rig.socket.events.opened()
        assertEquals(ConfigSync, rig.state)
        assertEquals(1, rig.transport.shellRequests.size)
        rig.configure()
        assertEquals(SessionStatus(Ready, LAN), rig.session.status)
        assertEquals(1, rig.transport.shellRequests.size)
        assertEquals(1, rig.configurations.size)
        assertEquals(listOf(Resolving, Authorizing, Opening, ConfigSync, Ready), rig.told.map { it.state })
    }

    @Test
    fun `the cached rows are there before anything is asked, and rows that can resume are not asked for`() {
        val store = FakeStore()
        store.shell = CachedShell.decode("""{"snapshotSequence":40,"threads":[],"projects":[]}""", ShellOrigin(SessionRig.IDENTITY, 1_000_000))
        val rig = SessionRig(store = store).started()
        assertEquals(40, rig.session.sync.shell.cursor)
        rig.describe()
        assertEquals(Authorizing, rig.state)
        assertTrue(rig.http.shellCalls.isEmpty(), "the socket brings what is new")
        rig.authorize()
        rig.socket.events.opened()
        assertEquals(40, rig.transport.shellRequests.single().afterSequence)

        val first = SessionRig().started()
        first.describe()
        assertEquals(null, first.http.shellCalls.single().resumeFrom, "without rows they are asked for while the ticket is on its way")
        assertTrue(first.link.sockets.isEmpty())
    }

    @Test
    fun `the first configuration of another machine ends it`() {
        val rig = SessionRig().started()
        rig.opened()
        rig.configure("env-2")
        assertEquals(Backoff, rig.state)
        assertEquals(SessionProblem.OtherMachine, rig.problem)
        assertTrue(rig.socket.isClosed)
        assertTrue(rig.configurations.isEmpty())
    }

    @Test
    fun `values that are no whole configuration do not make it ready`() {
        val rig = SessionRig().started()
        rig.opened().config!!.received(listOf(ConfigurationValue(null, "{\"type\":\"x\"}")))
        assertEquals(ConfigSync, rig.state)
        rig.configure()
        rig.socket.config!!.received(listOf(ConfigurationValue(null, "later")))
        assertEquals(3, rig.configurations.size)
        assertEquals(1, rig.transport.shellRequests.size)
    }

    // The route race

    private fun SessionRig.asked() = link.described.map { it.route.id }

    @Test
    fun `all routes are asked at once, the first right answer wins and the others are let go`() {
        val rig = SessionRig(listOf(LAN, TAILNET, PUBLIC)).started()
        assertEquals(listOf("lan", "tailnet", "public"), rig.asked())
        rig.describe("env-2", at = 0)
        assertEquals(Resolving, rig.state, "another machine at the address never wins")
        rig.describe(at = 1)
        assertEquals(SessionStatus(Authorizing, TAILNET), rig.session.status)
        assertTrue(rig.link.described.all { it.isCancelled })
        rig.describe(at = 2)
        assertEquals(SessionStatus(Authorizing, TAILNET), rig.session.status)
    }

    @Test
    fun `it is over when the last one has answered, and a silent nearby address does not hold it up`() {
        val rig = SessionRig(listOf(LAN, TAILNET)).started()
        rig.link.described[1].done(LinkAnswer.Failed(SessionProblem.Unreachable))
        rig.clock.advance(5_000)
        assertEquals(Resolving, rig.state, "nothing says yet that there is no network")
        rig.describe("env-2", at = 0)
        assertEquals(SessionStatus(Backoff, problem = SessionProblem.OtherMachine), rig.session.status)

        val away = SessionRig(listOf(LAN, PUBLIC)).started()
        away.link.described[1].done(LinkAnswer.Failed(SessionProblem.Unreachable))
        away.clock.advance(2_499)
        assertEquals(Resolving, away.state)
        away.clock.advance(1)
        assertEquals(Backoff, away.state)
    }

    // The better route

    /** Connected over the tunnel, before the nearby address was known. */
    private fun tunnelled() = SessionRig(listOf(PUBLIC)).started().also {
        it.ready()
        it.routes = listOf(LAN, PUBLIC)
        it.session.routesChanged()
    }

    @Test
    fun `an address the machine tells of is moved to when it answers, with the ticket in hand`() {
        val rig = tunnelled()
        val tunnel = rig.socket
        assertEquals(listOf("public", "lan"), rig.asked())
        rig.describe()
        assertEquals(Ready, rig.state)
        assertFalse(tunnel.isClosed)
        rig.authorize()
        assertTrue(tunnel.isClosed)
        assertEquals(LAN, rig.link.used)
        rig.socket.events.opened()
        rig.configure()
        assertEquals(SessionStatus(Ready, LAN), rig.session.status)
        rig.clock.advance(1_000)
        assertEquals(2, rig.asked().size, "nothing is better than this")
    }

    @Test
    fun `one that is silent is asked again now and then, and one that does not let us in is left alone`() {
        val silent = tunnelled()
        silent.socket.onPing = { silent.socket.frames++ }
        silent.link.described.last().done(LinkAnswer.Failed(SessionProblem.Unreachable))
        silent.clock.advance(60_000)
        assertEquals(3, silent.asked().size)
        assertEquals(Ready, silent.state)

        val broken = tunnelled()
        broken.describe()
        broken.authorize()
        broken.socket.events.closed()
        assertEquals(Backoff, broken.state)
        broken.clock.advance(250)
        assertEquals(listOf("public", "lan", "public"), broken.asked(), "the way that works is not raced against it")
        broken.ready()
        assertEquals(SessionStatus(Ready, PUBLIC), broken.session.status)
        assertEquals(3, broken.asked().size)
    }

    @Test
    fun `a command that waits for its reply is not cut off by a move`() {
        val rig = SessionRig(listOf(PUBLIC)).started()
        val tunnel = rig.ready().apply { onPing = { frames++ } }
        rig.session.sync.submit(dev.terncode.sync.outbox.NewCommand("thread-1", dev.terncode.sync.outbox.Effect.Message) { c, m -> """{"commandId":"$c","messageId":"$m","text":"x"}""" })
        rig.routes = listOf(LAN, PUBLIC)
        rig.session.routesChanged()
        rig.describe()
        rig.authorize()
        assertFalse(tunnel.isClosed)
        tunnel.replies.values.last()(dev.terncode.sync.outbox.OutboxReply.Accepted(12))
        rig.clock.advance(5_000)
        rig.describe()
        rig.authorize()
        assertTrue(tunnel.isClosed)
    }

    @Test
    fun `an address that is learned while the routes are asked runs along`() {
        val rig = SessionRig(listOf(PUBLIC)).started()
        rig.routes = listOf(LAN, PUBLIC)
        rig.session.routesChanged()
        rig.describe(at = 1)
        assertEquals(SessionStatus(Authorizing, LAN), rig.session.status)
    }

    @Test
    fun `routes are read anew at each attempt, and without any it waits for the user`() {
        val rig = SessionRig(emptyList()).started()
        assertEquals(SessionStatus(Blocked, problem = SessionProblem.NoRoute), rig.session.status)
        rig.clock.advance(3_600_000)
        assertTrue(rig.link.described.isEmpty())
        rig.routes = listOf(PUBLIC)
        rig.session.retryNow()
        assertEquals(listOf("public"), rig.asked())
    }

    // What does not go away by itself

    @Test
    fun `another protocol blocks, and coming back to the app looks again`() {
        for ((protocol, problem) in listOf(1 to SessionProblem.ServerTooOld, 3 to SessionProblem.ClientTooOld)) {
            val rig = SessionRig().started()
            rig.describe(protocol = protocol)
            assertEquals(SessionStatus(Blocked, problem = problem), rig.session.status)
            rig.clock.advance(3_600_000)
            assertEquals(1, rig.link.described.size)
            assertTrue(rig.link.authorized.isEmpty(), "no credential goes to it")
            rig.session.foreground()
            rig.ready()
            assertNull(rig.problem)
        }
    }

    @Test
    fun `a pairing that was taken back blocks and is not asked about again by itself`() {
        val rig = SessionRig().started()
        rig.describe()
        rig.link.authorized.last().done(LinkAnswer.Failed(SessionProblem.NotPaired))
        assertEquals(SessionStatus(Blocked, problem = SessionProblem.NotPaired), rig.session.status)
        rig.clock.advance(3_600_000)
        rig.session.networkChanged()
        assertEquals(1, rig.link.described.size)
    }

    @Test
    fun `an approval that is pending is waited for`() {
        val rig = SessionRig().started()
        rig.describe()
        rig.link.authorized.last().done(LinkAnswer.Failed(SessionProblem.ApprovalPending))
        assertEquals(SessionStatus(Backoff, problem = SessionProblem.ApprovalPending), rig.session.status)
        rig.clock.advance(250)
        assertEquals(Resolving, rig.state)
        assertEquals(SessionProblem.ApprovalPending, rig.problem, "still the reason that is shown")
    }

    // Steps that hang

    @Test
    fun `every step has an end`() {
        val steps = listOf<Pair<Long, SessionRig.() -> Unit>>(15_000L to {}, 15_000L to { describe() }, 15_000L to { describe(); authorize() })
        for ((limit, reach) in steps) {
            val rig = SessionRig().started().apply(reach)
            rig.clock.advance(limit - 1)
            assertFalse(rig.state == Backoff)
            rig.clock.advance(1)
            assertEquals(SessionStatus(Backoff, problem = SessionProblem.Unreachable), rig.session.status)
            assertTrue(rig.link.sockets.all { it.isClosed })
        }
    }

    @Test
    fun `a configuration that does not come ends the socket although it answers pings`() {
        val rig = SessionRig().started()
        val socket = rig.opened().apply { onPing = { frames++ } }
        rig.clock.advance(29_999)
        assertEquals(ConfigSync, rig.state)
        rig.clock.advance(1)
        assertEquals(Backoff, rig.state)
        assertTrue(socket.isClosed)
    }

    @Test
    fun `answers that come too late change nothing`() {
        val rig = SessionRig().started()
        rig.describe()
        val late = rig.link.authorized.last()
        rig.clock.advance(15_000 + 250)
        assertEquals(Resolving, rig.state)
        late.done(LinkAnswer.Given(FakeLink.Ticket()))
        assertTrue(rig.link.sockets.isEmpty())
        val first = rig.opened()
        first.events.closed()
        rig.clock.advance(1_000)
        rig.ready()
        first.events.closed()
        first.events.opened()
        rig.configure(of = first, id = "env-2")
        assertEquals(Ready, rig.state)
        assertEquals(ENV, SessionRig.ENV)
    }

    @Test
    fun `stop lets go of everything, start begins anew`() {
        val rig = SessionRig().started()
        val socket = rig.ready()
        rig.session.stop()
        assertEquals(SessionStatus(Idle), rig.session.status)
        assertTrue(socket.isClosed)
        rig.clock.advance(3_600_000)
        rig.session.foreground()
        rig.session.networkChanged()
        rig.session.retryNow()
        assertEquals(1, rig.link.described.size)
        rig.session.start()
        rig.session.start()
        assertEquals(2, rig.link.described.size)
        rig.ready()
        assertEquals(2, rig.transport.shellRequests.size)
        rig.session.stop()
        rig.session.start()
        rig.session.stop()
        assertTrue(rig.link.described.last().isCancelled)
        assertTrue(rig.clock.isIdle)
    }
}
