package dev.terncode.testing.outbox

import dev.terncode.testing.outbox.Fate.AppliedThenRefused
import dev.terncode.testing.outbox.Fate.Busy
import dev.terncode.testing.outbox.Fate.Hangs
import dev.terncode.testing.outbox.Fate.NeverArrives
import dev.terncode.testing.outbox.Fate.RefusedEarly
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Decision 011.2. T3 can apply a command and then fail (`Orchestrator.ts`, what follows `commitCommand` in
 * `dispatchWithReceiptEffect`), and it can be too busy to find the receipt of a repeat. Which refusals are final is in
 * [dev.terncode.testing.net.T3Refusals].
 */
abstract class OutboxRefusalSuite(private val factory: OutboxFactory) {
    private fun world(vararg fates: Fate) = OutboxWorld(factory, strict = true, third = true).also {
        it.fates += fates
        it.server.refuse += "bad"
    }

    private fun OutboxWorld.status(id: String) = outbox.status(id)

    private fun OutboxWorld.reconnect() { disconnect(); online() }

    private fun assertConfirmed(world: OutboxWorld, id: String) = assertTrue(world.status(id).let { it == null || it == Status.Confirmed }, "${world.status(id)}")

    // The first send

    @Test
    fun `applied, then refused, is not refused`() {
        val world = world(AppliedThenRefused).apply { online() }
        val id = world.send("hello")
        world.answer()
        assertEquals(Status.Unknown, world.status(id))
        assertFalse(world.discard(id), "nobody has looked since")
        world.stream()
        assertConfirmed(world, id)
        world.runClean(THREADS)
        assertEquals(1, world.sends(id).size)
        assertEquals(1, world.server.runs.size)
    }

    @Test
    fun `applied, then refused, then a restart or a lost socket`() {
        for (restart in listOf(false, true)) {
            val world = world(AppliedThenRefused).apply { online() }
            val id = world.send("hello")
            world.answer()
            if (restart) world.crash() else world.disconnect()
            assertEquals(Status.Unknown, world.status(id))
            world.runClean(THREADS)
            assertConfirmed(world, id)
            assertEquals(1, world.server.runs.size)
        }
    }

    @Test
    fun `a refusal that says nothing certain is unknown, and comes to an end`() {
        val world = world(Busy).apply { online() }
        val id = world.send("hello")
        world.answer()
        assertEquals(Status.Unknown, world.status(id))
        world.runClean(THREADS)
        assertTrue(world.status(id) in setOf(null, Status.Confirmed, Status.NotDelivered), "${world.status(id)}")
        assertEquals(if (world.status(id) == Status.NotDelivered) 0 else 1, world.server.runs.size)
    }

    @Test
    fun `nothing goes out in the thread before a look-up after such a refusal, other threads do not wait`() {
        val world = world(Busy).apply { online() }
        world.send("hello")
        world.answer()
        val next = world.send("next")
        val other = world.send("other", B)
        assertEquals(listOf(0, 1), listOf(next, other).map { world.sends(it).size })
        world.runClean(THREADS)
        assertEquals(1, world.sends(next).size)
    }

    /** Most of what T3 refuses while it plans a command is a generic dispatch error on the wire. */
    @Test
    fun `a rejection that does not look like one ends as rejected or not delivered`() {
        val world = world()
        world.server.refusalKind = Refusal.Ambiguous
        world.online()
        val id = world.send("bad")
        world.answer()
        assertEquals(Status.Unknown, world.status(id))
        world.runClean(THREADS)
        assertTrue(world.status(id) in setOf(Status.Rejected, Status.NotDelivered), "${world.status(id)}")
        assertTrue(world.sends(id).size <= OutboxWorld.MAX_SENDS)
    }

    @Test
    fun `a refusal that is decided before anything is written is final for a first send`() {
        val world = world(RefusedEarly).apply { online() }
        val id = world.send("hello")
        world.answer()
        assertEquals(Status.Rejected, world.status(id))
        world.runClean(THREADS)
        assertEquals(Status.Rejected, world.status(id))
        assertEquals(1, world.sends(id).size)
    }

    // A repeat

    /** The first send arrives late, after [fate] has refused the repeat. */
    private fun refusedRepeat(fate: Fate): Pair<OutboxWorld, String> {
        val world = world(Hangs, fate).apply { online() }
        val id = world.send("hello")
        val first = world.sends(id).single().command
        world.reconnect()
        assertEquals(2, world.sends(id).size, "looked up, absent, sent again")
        world.server.handle(first)
        world.answer()
        assertEquals(Status.Unknown, world.status(id), "$fate says nothing about the first send")
        return world to id
    }

    @Test
    fun `a refused repeat is unknown, whatever refused it`() {
        for (fate in listOf(Busy, RefusedEarly)) {
            val (world, id) = refusedRepeat(fate)
            assertFalse(world.discard(id), "$fate: nobody has looked since")
            world.stream()
            assertConfirmed(world, id)
            world.runClean(THREADS)
            assertEquals(1, world.server.runs.size)
        }
    }

    @Test
    fun `a refused repeat is unknown after a restart`() {
        for (fate in listOf(Busy, RefusedEarly)) {
            val (world, id) = refusedRepeat(fate)
            world.crash()
            assertEquals(Status.Unknown, world.status(id))
            world.runClean(THREADS)
            assertConfirmed(world, id)
        }
    }

    @Test
    fun `a repeat that the server says was rejected before is rejected`() {
        val world = world(Hangs).apply { online() }
        val id = world.send("bad")
        world.server.handle(world.sends(id).single().command)
        world.reconnect()
        world.answer()
        assertEquals(2, world.sends(id).size)
        assertEquals(Status.Rejected, world.status(id))
        world.runClean(THREADS)
        assertEquals(2, world.sends(id).size)
    }

    @Test
    fun `the first refusal may come while the repeat is under way`() {
        val world = world(Hangs, Hangs).apply { online() }
        val id = world.send("hello")
        val first = world.sends(id).single().command
        world.reconnect()
        world.reply(id, Reply.Refused("Provider instance is disabled.", Refusal.BeforeAnything))
        assertEquals(Status.Unknown, world.status(id), "nobody can tell which send it is about")
        world.server.handle(first)
        world.stream()
        assertConfirmed(world, id)
    }

    // What ends a rejection

    @Test
    fun `a message that is visible is not rejected`() {
        for (live in listOf(true, false)) {
            val world = world(RefusedEarly).apply { online() }
            val id = world.send("hello")
            world.answer()
            assertEquals(Status.Rejected, world.status(id))
            world.server.handle(world.sends(id).single().command)
            if (live) world.stream() else world.reconnect()
            assertConfirmed(world, id)
            world.runClean(THREADS)
            assertEquals(1, world.sends(id).size)
        }
    }

    @Test
    fun `a later acceptance ends a rejection`() {
        val world = world(Hangs).apply { online() }
        val id = world.send("hello")
        val command = world.sends(id).single().command
        world.reply(id, Reply.Refused("Provider instance is disabled.", Refusal.BeforeAnything))
        assertEquals(Status.Rejected, world.status(id))
        world.reply(id, world.server.handle(command))
        assertTrue(world.status(id) in setOf(null, Status.Acked, Status.Confirmed), "${world.status(id)}")
        world.runClean(THREADS)
        assertConfirmed(world, id)
        assertEquals(1, world.sends(id).size)
    }

    @Test
    fun `an ambiguous refusal after a look-up takes back not delivered`() {
        val world = world(Hangs).apply { online() }
        val id = world.send("hello")
        val command = world.sends(id).single().command
        world.disconnect()
        world.offline(130)
        world.online()
        world.settled()
        assertEquals(Status.NotDelivered, world.status(id))
        world.server.handle(command)
        world.reply(id, Reply.Refused("Failed to dispatch orchestration command.", Refusal.Ambiguous))
        assertNotEquals(Status.NotDelivered, world.status(id), "it was alive after the look-up")
        assertFalse(world.discard(id))
        world.runClean(THREADS)
        assertConfirmed(world, id)
    }

    @Test
    fun `a refusal does not take an acceptance back`() {
        for (refusal in Refusal.entries) {
            val world = world().apply { online() }
            val id = world.send("hello")
            world.answer()
            assertEquals(Status.Acked, world.status(id))
            world.reply(id, Reply.Refused("no", refusal))
            assertTrue(world.status(id) in setOf(null, Status.Acked, Status.Confirmed), "$refusal: ${world.status(id)}")
            world.runClean(THREADS)
            assertEquals(1, world.sends(id).size)
        }
    }

    // Answers and Stop

    @Test
    fun `an ambiguous refusal of an answer`() {
        for (fate in listOf(AppliedThenRefused, Busy)) {
            val world = world(fate)
            world.server.pending[A] = mutableSetOf("request-1")
            world.online()
            val id = requireNotNull(world.submit(AnswerRequest(A, "request-1", "accept")))
            world.answer()
            assertTrue(world.status(id) in setOf(Status.Unknown, Status.AnsweredElsewhere), "$fate: ${world.status(id)}")
            world.runClean(THREADS)
            val ends = setOf(null, Status.Confirmed, Status.AnsweredElsewhere) + if (fate == Busy) setOf(Status.NotDelivered) else emptySet()
            assertTrue(world.status(id) in ends, "$fate: ${world.status(id)}")
        }
    }

    @Test
    fun `an ambiguous refusal of a Stop`() {
        val world = world(Busy).apply { online() }
        val id = requireNotNull(world.stop(StopRun(A, "run-1")))
        world.answer()
        assertEquals(Status.Unknown, world.status(id))
        world.runClean(THREADS)
        assertNotEquals(Status.Rejected, world.status(id))
        assertTrue(world.sends(id).size <= OutboxWorld.MAX_SENDS)
    }

    @Test
    fun `three refusals that say nothing are three sends`() {
        val world = world(Busy, Busy, Busy, Busy, Busy).apply { online() }
        val id = world.send("hello")
        repeat(12) { world.answer(); world.disconnect(); world.online(); world.advance(2_000) }
        assertTrue(world.sends(id).size <= OutboxWorld.MAX_SENDS)
        assertEquals(Status.Unknown, world.status(id), "half a minute has not passed since the last send, or it was sent three times")
        world.waitForTheEnd()
        world.reconnect()
        assertEquals(Status.NotDelivered, world.status(id))
    }

    @Test
    fun `a message that was never sent needs no look-up`() {
        val world = world(NeverArrives)
        val id = world.send("hello")
        assertTrue(world.discard(id))
    }
}
