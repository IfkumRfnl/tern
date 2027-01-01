package dev.terncode.sync

import dev.terncode.sync.SessionState.Backoff
import dev.terncode.sync.SessionState.ConfigSync
import dev.terncode.sync.SessionState.Ready
import dev.terncode.sync.SessionState.Resolving
import dev.terncode.sync.outbox.Effect
import dev.terncode.sync.outbox.NewCommand
import dev.terncode.sync.outbox.OutboxReply
import dev.terncode.sync.outbox.OutboxStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** PLAN.md 4.3 "Reconnect" and what a lost socket does to messages. */
class EnvironmentSessionLossTest {
    private fun up() = SessionRig().started().apply { ready() }

    // Waits

    /** Fails attempt after attempt and measures the waits between them. */
    private fun waits(rig: SessionRig, count: Int): List<Long> = List(count) {
        rig.link.described.last().done(LinkAnswer.Failed(SessionProblem.Unreachable))
        assertEquals(Backoff, rig.state)
        val before = rig.clock.now
        val asked = rig.link.described.size
        while (rig.link.described.size == asked && rig.clock.now - before < 60_000) rig.clock.advance(1)
        assertTrue(rig.link.described.size > asked, "the next attempt")
        rig.clock.now - before
    }

    @Test
    fun `the waits grow to 4 seconds and stay there`() {
        assertEquals(listOf(250L, 500, 1_000, 2_000, 4_000, 4_000, 4_000, 4_000, 4_000), waits(SessionRig().started(), 9))
    }

    @Test
    fun `jitter moves a wait by a fifth at most`() {
        val low = waits(SessionRig(random = 0.0).started(), 7)
        val high = waits(SessionRig(random = 1.0).started(), 7)
        assertEquals(listOf(200L, 400, 800, 1_600, 3_200, 3_200, 3_200), low)
        assertEquals(listOf(300L, 600, 1_200, 2_400, 4_800, 4_800, 4_800), high)
    }

    @Test
    fun `success starts the waits anew, but not one that lasts less than half a minute`() {
        val rig = SessionRig().started()
        waits(rig, 4)
        rig.ready()
        rig.socket.onPing = { rig.socket.frames++ }
        rig.clock.advance(29_999)
        rig.socket.events.closed()
        rig.clock.advance(3_999)
        assertEquals(Backoff, rig.state, "the fifth wait")
        rig.clock.advance(1)
        rig.ready()
        rig.socket.onPing = { rig.socket.frames++ }
        rig.clock.advance(30_000)
        rig.socket.events.closed()
        rig.clock.advance(249)
        assertEquals(Backoff, rig.state)
        rig.clock.advance(1)
        assertEquals(Resolving, rig.state)
    }

    @Test
    fun `the network or the user ends a wait`() {
        for (wake in listOf<(EnvironmentSession) -> Unit>({ it.networkChanged() }, { it.foreground() }, { it.retryNow() })) {
            val rig = SessionRig().started()
            waits(rig, 6)
            rig.link.described.last().done(LinkAnswer.Failed(SessionProblem.Unreachable))
            wake(rig.session)
            assertEquals(Resolving, rig.state)
            val asked = rig.link.described.size
            rig.clock.advance(14_999)
            assertEquals(asked, rig.link.described.size, "the wait that was skipped does not fire too")
        }
    }

    @Test
    fun `an attempt begun while the app was away begins again when it comes back, one begun in front goes on`() {
        val rig = SessionRig().started()
        rig.ready()
        rig.session.background()
        rig.socket.events.closed()
        rig.clock.advance(250)
        assertEquals(Resolving, rig.state)
        val asked = rig.link.described.size
        rig.session.foreground()
        assertEquals(Resolving, rig.state)
        assertEquals(asked + 1, rig.link.described.size)
        rig.session.foreground()
        assertEquals(asked + 1, rig.link.described.size, "this one began in front")
        rig.ready()
        assertEquals(Ready, rig.state)
    }

    @Test
    fun `a change of network while connecting starts again on the new one`() {
        val rig = SessionRig().started()
        val old = rig.opened()
        rig.session.networkChanged()
        assertTrue(old.isClosed)
        assertEquals(Resolving, rig.state)
        rig.ready()
        assertEquals(Ready, rig.state)
    }

    // Silence

    @Test
    fun `a healthy socket that is silent is never dropped`() {
        val rig = up()
        // An answer that takes nine seconds is slow, not gone.
        rig.socket.onPing = { val s = rig.socket; rig.clock.after(9_000) { s.frames++ } }
        rig.clock.advance(3_600_000)
        assertEquals(Ready, rig.state)
        assertEquals(1, rig.link.sockets.size)
    }

    @Test
    fun `behind a file on a slow line a socket may be silent for a minute, and no longer`() {
        val rig = up()
        rig.socket.isBesideFile = true
        rig.clock.advance(50_000)
        assertEquals(Ready, rig.state)
        // The file is through: the silence after it is measured by itself.
        rig.socket.isBesideFile = false
        rig.clock.advance(9_000)
        assertEquals(Ready, rig.state)
        rig.socket.frames++
        rig.clock.advance(5_000)
        rig.socket.isBesideFile = true
        rig.clock.advance(70_000)
        assertEquals(1, rig.told.count { it.state == Backoff })
    }

    @Test
    fun `a socket without a frame is dropped after 15 to 20 seconds`() {
        for (offset in 0L..4_999L step 833) {
            val rig = up()
            rig.clock.advance(offset)
            rig.socket.frames++
            rig.clock.advance(15_000)
            assertEquals(Ready, rig.state, "offset $offset: not before 15 s")
            assertTrue(rig.socket.pings >= 2, "it was asked before")
            rig.clock.advance(5_000)
            assertEquals(1, rig.told.count { it.state == Backoff }, "offset $offset: at 20 s")
        }
    }

    @Test
    fun `the watch begins with the socket, not with the configuration`() {
        val rig = SessionRig().started()
        rig.opened()
        assertEquals(ConfigSync, rig.state)
        rig.clock.advance(15_000)
        assertEquals(Backoff, rig.state)
        assertEquals(SessionProblem.Lost, rig.problem)
    }

    @Test
    fun `nothing is sent on a socket that has traffic`() {
        val rig = up()
        repeat(100) {
            rig.clock.advance(4_000)
            rig.socket.frames++
        }
        assertEquals(0, rig.socket.pings)
        rig.clock.advance(60_000)
        assertTrue(rig.socket.isClosed)
    }

    @Test
    fun `a change of network gives the socket three seconds`() {
        val rig = up()
        val alive = rig.socket.apply { onPing = { frames++ } }
        rig.session.networkChanged()
        rig.clock.advance(2_000)
        assertEquals(Ready, rig.state)
        alive.onPing = {}
        rig.session.networkChanged()
        rig.clock.advance(2_999)
        assertEquals(Ready, rig.state)
        rig.clock.advance(1)
        assertEquals(Backoff, rig.state)
        assertTrue(alive.isClosed)
    }

    @Test
    fun `a slow line is alive while parts of a large message arrive, also before the configuration`() {
        val rig = up()
        repeat(60) {
            rig.clock.advance(4_000)
            rig.socket.bytes += 700
        }
        assertEquals(Ready, rig.state)
        assertEquals(1, rig.link.sockets.size)
        val slow = SessionRig().started()
        slow.opened()
        repeat(60) {
            slow.clock.advance(4_000)
            slow.socket.bytes += 2_800
        }
        assertEquals(ConfigSync, slow.state)
        slow.configure()
        assertEquals(Ready, slow.state)
    }

    @Test
    fun `a message waits for what it names, Stop goes past it, and it is stored as it goes out`() {
        var there: String? = null
        val rig = SessionRig(ready = { if ("file" in it.payload) there?.let { id -> it.payload.replace("file", id) } else it.payload }).started().apply { ready() }
        val held = rig.send("file")
        val next = rig.send("after")
        assertTrue(sent(rig).isEmpty(), "what came later waits behind it")
        val stop = rig.session.sync.submit(NewCommand("thread-1", Effect.Receipt, isUrgent = true) { c, _ -> """{"commandId":"$c"}""" })
        assertEquals(listOf(stop), sent(rig))
        rig.socket.replies.getValue(stop)(OutboxReply.Accepted(1))
        assertEquals(listOf(stop), sent(rig))
        there = "up-1"
        rig.session.sync.lookAgain()
        assertEquals(listOf(stop, held), sent(rig))
        assertTrue("up-1" in rig.socket.dispatched.last().payload)
        assertTrue("up-1" in rig.rows.rows.getValue(held).command.payload)
        rig.socket.replies.getValue(held)(OutboxReply.Accepted(2))
        assertEquals(listOf(stop, held, next), sent(rig))
    }

    /** T3 #48468 (`RESUME_REPLACEMENT_AFTER`, connection/supervisor.ts at 2fe9f932). */
    @Test
    fun `a resume whose probe is unanswered after 150 ms gets a ticket beside the socket, and the first answer wins`() {
        val rig = up()
        val dead = rig.socket
        rig.session.foreground()
        rig.clock.advance(149)
        assertEquals(1, rig.link.authorized.size, "a healthy socket answers sooner")
        rig.clock.advance(1)
        assertEquals(2, rig.link.authorized.size)
        assertEquals(1, rig.link.described.size, "no new look up: the route stands")
        rig.authorize()
        assertTrue(dead.isClosed)
        assertEquals(2, rig.link.sockets.size)
        assertEquals(SessionProblem.Lost, rig.problem)
        rig.socket.events.opened()
        rig.configure()
        assertEquals(Ready, rig.state)
        rig.clock.advance(5_000)
        assertEquals(Ready, rig.state, "the old probe's limit does not end the new socket")

        val slow = up()
        val alive = slow.socket
        slow.session.foreground()
        slow.clock.advance(150)
        alive.frames++
        val late = FakeLink.Ticket()
        slow.link.authorized.last().done(LinkAnswer.Given(late))
        assertFalse(alive.isClosed, "the old socket answered first")
        assertTrue(late.isDiscarded || slow.link.authorized.last().isCancelled)
        assertEquals(1, slow.link.sockets.size)
        slow.clock.advance(5_000)
        assertEquals(Ready, slow.state)

    }

    /** T3 #70499 (connection/supervisor.ts at ededc82fb3). */
    @Test
    fun `on another network a new socket is looked for at once, and again while the old one is silent`() {
        val far = SessionRig(listOf(SessionRig.PUBLIC)).started().apply { ready() }
        val dead = far.socket
        val before = far.link.authorized.size
        far.session.networkChanged()
        assertEquals(before + 1, far.link.authorized.size)
        far.link.authorized.last().done(LinkAnswer.Failed(SessionProblem.Unreachable))
        far.clock.advance(249)
        assertEquals(before + 1, far.link.authorized.size)
        far.clock.advance(1)
        assertEquals(before + 2, far.link.authorized.size, "the network was not ready yet")
        far.authorize()
        assertTrue(dead.isClosed)
        assertFalse(far.link.authorized.last().isCancelled, "the socket it gave would close with it")
        far.socket.events.opened()
        far.configure()
        assertEquals(Ready, far.state)
    }

    @Test
    fun `out of the house the route with a name is gone in by at once, and a nearby address says who it is before it gets a token`() {
        val rig = SessionRig(listOf(SessionRig.LAN, SessionRig.PUBLIC)).started()
        rig.describe(at = 0)
        rig.link.authorized.last { it.route == SessionRig.LAN }.done(LinkAnswer.Given(FakeLink.Ticket()))
        rig.socket.events.opened()
        rig.configure()
        val asked = rig.link.described.size
        val entered = rig.link.authorized.size
        rig.session.networkChanged()
        assertEquals(listOf(SessionRig.LAN), rig.link.described.drop(asked).map { it.route })
        assertEquals(listOf(SessionRig.PUBLIC), rig.link.authorized.drop(entered).map { it.route })
        rig.describe("another machine")
        assertEquals(entered + 1, rig.link.authorized.size, "a stranger at the same address gets nothing")
        rig.authorize()
        assertEquals(SessionRig.PUBLIC, rig.socket.route)
    }

    @Test
    fun `a look at a socket that is gone already does not harm the next one`() {
        val rig = up()
        rig.session.networkChanged()
        rig.socket.events.closed()
        rig.clock.advance(250)
        rig.ready()
        rig.clock.advance(1_750)
        assertEquals(Ready, rig.state)
    }

    @Test
    fun `coming to the foreground subscribes again from the cursors`() {
        val rig = up()
        rig.session.sync.openThread("thread-1") { _, _ -> }
        rig.synchronize(Synthetic.snapshot(sequence = 100))
        rig.socket.onPing = { rig.socket.frames++ }
        rig.session.foreground()
        assertEquals(1, rig.socket.pings)
        assertEquals(100, rig.transport.threadRequests.last().afterSequence)
        assertEquals(2, rig.transport.shellRequests.size)
        rig.clock.advance(2_000)
        assertEquals(Ready, rig.state)
    }

    // Loss

    @Test
    fun `a lost socket resumes the open thread from its cursor on the next one`() {
        val rig = up()
        rig.session.sync.openThread("thread-1") { _, _ -> }
        rig.synchronize(Synthetic.snapshot(sequence = 100), Synthetic.event(140, "message.updated", Synthetic.message(1)))
        val sink = rig.transport.threadSinks.last()
        rig.socket.events.closed()
        assertEquals(SessionProblem.Lost, rig.problem)
        sink.received(listOf(dev.terncode.sync.thread.ThreadInput.decode(Synthetic.event(150, "message.updated", Synthetic.message(2)))))
        rig.clock.advance(250)
        rig.ready()
        assertEquals(140, rig.transport.threadRequests.last().afterSequence)
        assertNull(rig.problem)
    }

    @Test
    fun `the end of the configuration stream ends the socket`() {
        for (failure in listOf(StreamFailure.Defect, StreamFailure.Refused("x"), StreamFailure.Refused("x", authorization = true))) {
            val rig = up()
            rig.socket.config!!.failed(failure)
            assertEquals(Backoff, rig.state)
            assertTrue(rig.socket.isClosed)
        }
    }

    // Messages

    private fun SessionRig.send(text: String = "hello") = session.sync.submit(NewCommand("thread-1", Effect.Message) { c, m -> """{"commandId":"$c","messageId":"$m","text":"$text"}""" })

    private fun SessionRig.message(id: String) = session.sync.command(id)!!.messageId!!

    private fun sent(rig: SessionRig) = rig.link.sockets.flatMap { it.dispatched }.map { it.commandId }

    @Test
    fun `a reply finds its command`() {
        val rig = up()
        val ok = rig.send()
        rig.socket.replies.getValue(ok)(OutboxReply.Accepted(12))
        assertEquals(OutboxStatus.Acked, rig.session.sync.status(ok))
        val bad = rig.send()
        rig.socket.replies.getValue(bad)(OutboxReply.Refused("no"))
        assertEquals("no", rig.session.sync.refusal(bad))
    }

    @Test
    fun `a message of which nobody knows is looked up on the next socket, and goes again once if it is not there`() {
        val rig = up()
        val id = rig.send()
        val stale = rig.socket.replies.getValue(id)
        rig.socket.events.closed()
        assertEquals(OutboxStatus.Unknown, rig.session.sync.status(id))
        stale(OutboxReply.Accepted(5))
        assertEquals(OutboxStatus.Unknown, rig.session.sync.status(id), "an answer of a socket that is gone")
        rig.clock.advance(250)
        rig.ready()
        assertEquals(1, sent(rig).size, "not before the thread was looked at")
        assertEquals("thread-1", rig.transport.threadRequests.last().threadId)
        rig.synchronize(Synthetic.snapshot(items = 1))
        assertEquals(listOf(id, id), sent(rig))
        assertEquals(1, rig.link.sockets.flatMap { it.dispatched }.toSet().size, "the identical command")
        stale(OutboxReply.Refused("late"))
        assertEquals(OutboxStatus.InFlight, rig.session.sync.status(id), "not even while it is under way again")
    }

    @Test
    fun `a message that is there does not go again`() {
        val rig = up()
        val id = rig.send()
        val message = rig.message(id)
        rig.socket.events.closed()
        rig.clock.advance(250)
        rig.ready()
        rig.synchronize(Synthetic.snapshot(sequence = 5, items = 1), Synthetic.event(6, "message.updated", Synthetic.message(1).replace("message-1", message)))
        assertEquals(listOf(id), sent(rig))
        assertTrue(rig.session.sync.isConfirmed(id))
        assertTrue(rig.rows.rows.isEmpty())
    }

    @Test
    fun `an answer that says nothing closes the socket, so that the message is looked up`() {
        val rig = up()
        val id = rig.send()
        rig.socket.replies.getValue(id)(null)
        rig.clock.advance(0)
        assertEquals(Backoff, rig.state)
        assertTrue(rig.socket.isClosed)
        assertEquals(OutboxStatus.Unknown, rig.session.sync.status(id))
    }

    @Test
    fun `a reply that does not come for 30 seconds closes the socket although it is alive`() {
        val rig = up()
        rig.socket.onPing = { rig.socket.frames++ }
        val id = rig.send()
        rig.clock.advance(30_000)
        assertEquals(Ready, rig.state)
        rig.clock.advance(2_000)
        assertEquals(OutboxStatus.Unknown, rig.session.sync.status(id))
        assertEquals(2, rig.link.described.size)
    }

    @Test
    fun `a socket that throws when something is sent is closed, and the message is looked up`() {
        val rig = up()
        rig.socket.isBroken = true
        val id = rig.send()
        assertEquals(OutboxStatus.Unknown, rig.session.sync.status(id))
        rig.clock.advance(0)
        assertEquals(Backoff, rig.state)
        assertTrue(rig.socket.isClosed)
        rig.clock.advance(250)
        rig.ready()
        rig.synchronize(Synthetic.snapshot(items = 1))
        assertEquals(listOf(id), sent(rig))
    }

    @Test
    fun `listeners that throw end nothing, and each command is told`() {
        val rig = up()
        rig.isThrowing = true
        val id = rig.send()
        rig.socket.replies.getValue(id)(OutboxReply.Refused("no"))
        assertEquals(listOf(id, id), rig.commands)
        rig.socket.events.closed()
        rig.clock.advance(250)
        rig.ready()
        assertEquals(Ready, rig.state)
    }

    @Test
    fun `a session that was closed stays closed`() {
        val rig = up()
        rig.session.close()
        val told = rig.told.size
        rig.session.start()
        rig.session.retryNow()
        rig.clock.advance(60_000)
        assertEquals(told, rig.told.size)
        assertTrue(rig.socket.isClosed)
        assertTrue(rig.clock.isIdle)
    }

    @Test
    fun `nothing is sent without a ready socket, all of it goes in order when there is one`() {
        val rig = SessionRig().started()
        val one = rig.send("one")
        val two = rig.send("two")
        rig.opened()
        assertTrue(sent(rig).isEmpty(), "not before the configuration said which machine this is")
        rig.configure()
        assertEquals(listOf(one), sent(rig))
        rig.socket.replies.getValue(one)(OutboxReply.Accepted(1))
        assertEquals(listOf(one, two), sent(rig))
    }

    @Test
    fun `a store that cannot write does not end the attempts, and a message that could not be stored is an error`() {
        val rig = SessionRig()
        rig.started().ready()
        rig.send()
        rig.rows.isFull = true
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException::class.java) { rig.send("two") }
        rig.socket.events.closed()
        assertEquals(Backoff, rig.state)
        rig.rows.isFull = false
        rig.clock.advance(250)
        rig.ready()
        assertEquals(Ready, rig.state)
        assertEquals(1, rig.session.sync.commands().size, "nothing is kept of the one that was refused")
    }

    @Test
    fun `what a process that was killed left behind is looked up before it goes again`() {
        val rows = Rows()
        val first = SessionRig(rows = rows).started().apply { ready() }
        val id = first.send()
        assertFalse(rows.rows.isEmpty())
        val next = SessionRig(rows = rows).started()
        next.ready()
        assertTrue(sent(next).isEmpty())
        next.synchronize(Synthetic.snapshot(items = 1))
        assertEquals(listOf(id), sent(next))
    }
}
