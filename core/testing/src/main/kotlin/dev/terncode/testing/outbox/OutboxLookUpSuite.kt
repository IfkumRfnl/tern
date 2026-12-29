package dev.terncode.testing.outbox

import dev.terncode.testing.outbox.Fate.AnswerLost
import dev.terncode.testing.outbox.Fate.Hangs
import dev.terncode.testing.outbox.Fate.NeverArrives
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Decision 008.1 and 008.4: what may be said and done before a look-up, and that everything comes to an end. */
abstract class OutboxLookUpSuite(private val factory: OutboxFactory) {
    private fun world(vararg fates: Fate) = OutboxWorld(factory, strict = true).also { it.fates += fates }

    /** The user sends [text], the socket dies, and the two minutes pass without a connection. */
    private fun expired(fate: Fate, text: String = "hello"): Pair<OutboxWorld, String> {
        val world = world(fate).apply { online() }
        val id = world.send(text)
        world.disconnect()
        world.offline(130)
        assertEquals(Status.Unknown, world.outbox.status(id), "nobody has looked")
        return world to id
    }

    /** Takes [id] back and, if that is allowed, sends something else instead. */
    private fun OutboxWorld.replace(id: String, text: String): String? = if (discard(id)) submit(SendMessage(A, text, replaces = id)) else null

    @Test
    fun `given up without a connection it is unknown, before and after a restart`() {
        val (world, id) = expired(NeverArrives)
        world.crash()
        world.offline(5)
        assertEquals(Status.Unknown, world.outbox.status(id))
        world.online()
        world.settled()
        assertEquals(Status.NotDelivered, world.outbox.status(id))
        world.runClean(THREADS)
        assertEquals(1, world.sends(id).size)
    }

    @Test
    fun `a connection and another thread are not a look-up`() {
        val (world, id) = expired(NeverArrives)
        world.connect()
        world.advance(1_000)
        assertEquals(Status.Unknown, world.outbox.status(id))
        world.synchronize(B)
        world.advance(1_000)
        assertEquals(Status.Unknown, world.outbox.status(id), "another thread says nothing about this one")
        world.synchronize(A)
        world.settled()
        assertEquals(Status.NotDelivered, world.outbox.status(id))
    }

    @Test
    fun `given up after three sends it is unknown until the look-up`() {
        val world = world(NeverArrives, NeverArrives, NeverArrives)
        world.online()
        val id = world.send("hello")
        repeat(2) { world.online(); world.advance(1_000) }
        assertEquals(3, world.sends(id).size)
        world.offline(5)
        assertEquals(Status.Unknown, world.outbox.status(id))
        world.online()
        world.waitForTheEnd()
        assertEquals(Status.NotDelivered, world.outbox.status(id))
    }

    @Test
    fun `expired, discarded, and the first did arrive, so there is one run`() {
        val (world, first) = expired(AnswerLost)
        world.replace(first, "hello again")
        world.runClean(THREADS)
        assertEquals(listOf(first), world.server.runs.map { it.commandId })
    }

    @Test
    fun `the same with a restart in between`() {
        val (world, first) = expired(AnswerLost)
        world.replace(first, "hello again")
        world.crash()
        world.runClean(THREADS)
        assertEquals(listOf(first), world.server.runs.map { it.commandId })
    }

    @Test
    fun `expired, discarded, and the first did not arrive, so the second runs, once`() {
        for (restart in listOf(false, true)) {
            val (world, first) = expired(NeverArrives)
            var second = world.replace(first, "hello again")
            if (restart) world.crash()
            world.online()
            if (second == null) {
                world.settled()
                assertEquals(Status.NotDelivered, world.outbox.status(first), "refused, so it is still there")
                second = world.replace(first, "hello again")
            }
            world.runClean(THREADS)
            assertEquals(listOf(second), world.server.runs.map { it.commandId })
            assertEquals(1, world.sends(first).size)
        }
    }

    @Test
    fun `discarded while it is in flight or uncertain, and it arrives, so there is one run`() {
        for (isConnected in listOf(true, false)) {
            val world = world(Hangs).apply { online() }
            val first = world.send("hello")
            val command = world.sends(first).single().command
            if (!isConnected) world.disconnect()
            world.replace(first, "hello again")
            world.server.handle(command)
            if (isConnected) world.stream()
            world.runClean(THREADS)
            assertEquals(listOf(first), world.server.runs.map { it.commandId }, "connected: $isConnected")
        }
    }

    @Test
    fun `an acknowledged message cannot be replaced`() {
        val world = world().apply { online() }
        val first = world.send("hello")
        world.answer()
        assertFalse(world.discard(first) && world.outbox.status(first) == null, "it has a receipt, so it arrived")
        world.runClean(THREADS)
        assertEquals(1, world.server.runs.size)
    }

    @Test
    fun `what was not delivered can be discarded, also for the next start`() {
        val (world, id) = expired(NeverArrives)
        world.online()
        world.settled()
        assertTrue(world.discard(id))
        assertNull(world.outbox.status(id))
        world.crash()
        assertNull(world.outbox.status(id))
        world.runClean(THREADS)
        assertEquals(1, world.sends(id).size)
        assertNull(world.disk[id])
    }

    @Test
    fun `what was never sent can be discarded without a connection`() {
        val world = world()
        val first = world.send("one")
        val second = world.send("two")
        assertTrue(world.discard(first))
        assertNull(world.outbox.status(first))
        world.crash()
        world.runClean(THREADS)
        assertEquals(listOf(second), world.sent.map { it.command.commandId })
    }

    @Test
    fun `retry after expiry, then a permanent 404, comes to an end`() {
        for (fates in listOf(emptyList(), listOf(NeverArrives, NeverArrives, NeverArrives))) {
            val (world, id) = expired(NeverArrives)
            world.online()
            world.disconnect()
            world.delete(A)
            world.retry(id)
            world.fates += fates
            repeat(10) { world.disconnect(); world.online(); world.answer(); world.advance(5_000) }
            world.runClean(THREADS)
            assertTrue(world.outbox.status(id) in setOf(Status.NotDelivered, Status.Rejected), "${world.outbox.status(id)}")
            assertTrue(world.discard(id))
            assertNull(world.outbox.status(id))
        }
    }

    @Test
    fun `the clock of a retried command starts at the retry`() {
        val (world, id) = expired(NeverArrives)
        world.online()
        world.settled()
        world.disconnect()
        world.offline(3_600, step = 60_000)
        world.retry(id)
        world.advance(110_000)
        world.online()
        world.advance(1_000)
        assertEquals(2, world.sends(id).size, "110 s after the retry")
        world.runClean(THREADS)
        assertEquals(Status.Confirmed, world.outbox.status(id) ?: Status.Confirmed)
    }

    @Test
    fun `a retry that finds no connection for two minutes is given up like the first time`() {
        val (world, id) = expired(NeverArrives)
        world.online()
        world.settled()
        world.disconnect()
        world.retry(id)
        world.offline(130)
        world.online()
        world.advance(1_000)
        assertEquals(1, world.sends(id).size)
        assertEquals(Status.NotDelivered, world.outbox.status(id))
        val second = world.send("next")
        world.runClean(THREADS)
        assertEquals(1, world.sends(second).size, "it holds nothing up")
    }

    @Test
    fun `a retried command is sent three times at most, and can be retried again`() {
        val (world, id) = expired(NeverArrives)
        for (round in 1..2) {
            world.online()
            world.settled()
            repeat(3) { world.fates += NeverArrives }
            world.retry(id)
            repeat(10) { world.online(); world.advance(2_000) }
            world.waitForTheEnd()
            assertEquals(1 + 3 * round, world.sends(id).size)
            assertEquals(Status.NotDelivered, world.outbox.status(id))
        }
        world.retry(id)
        world.runClean(THREADS)
        assertEquals(1, world.server.runs.size)
    }

    @Test
    fun `a 404 is a look-up that found nothing`() {
        val (world, id) = expired(NeverArrives)
        world.delete(A)
        world.online()
        world.settled()
        assertEquals(Status.NotDelivered, world.outbox.status(id))
        assertTrue(world.discard(id))
    }

    @Test
    fun `a thread that is deleted holds nothing up and leaves nothing open`() {
        for (fate in listOf(Hangs, AnswerLost, NeverArrives)) {
            val world = world(fate).apply { online() }
            world.send("one")
            world.send("two")
            world.delete(A)
            world.runClean(THREADS)
            world.send("three")
            world.runClean(THREADS)
        }
    }

    @Test
    fun `an acknowledged message of a deleted thread is not called lost`() {
        val world = world().apply { online() }
        val id = world.send("hello")
        world.answer()
        world.delete(A)
        world.runClean(THREADS)
        assertTrue(world.outbox.status(id) in setOf(null, Status.Acked, Status.Confirmed), "${world.outbox.status(id)}")
        assertEquals(1, world.sends(id).size)
    }

    @Test
    fun `where no look-up is possible the user can discard`() {
        val (world, id) = expired(NeverArrives)
        world.server.unreadable += A
        world.online()
        world.advance(1_000)
        assertEquals(Status.Unknown, world.outbox.status(id), "nobody can know")
        assertTrue(world.discard(id))
        assertNull(world.outbox.status(id))
        world.crash()
        val next = world.send("next")
        world.runClean(THREADS)
        assertEquals(1, world.sends(id).size)
        assertEquals(1, world.sends(next).size, "it holds nothing up")
    }

    @Test
    fun `a thread that can be looked up again is looked up`() {
        val (world, id) = expired(AnswerLost)
        world.server.unreadable += A
        world.online()
        world.disconnect()
        world.server.unreadable -= A
        world.runClean(THREADS)
        assertEquals(1, world.sends(id).size)
        assertTrue(world.outbox.status(id).let { it == null || it == Status.Confirmed })
    }

    @Test
    fun `retry does nothing for a command that is not given up`() {
        val world = world().apply { online() }
        val inFlight = world.send("one")
        world.retry(inFlight)
        assertEquals(Status.InFlight, world.outbox.status(inFlight))
        world.answer()
        world.retry(inFlight)
        assertEquals(Status.Acked, world.outbox.status(inFlight))
        val queued = world().run { send("two").also { retry(it) }.let(outbox::status) }
        assertEquals(Status.Queued, queued)
        world.server.refuse += "bad"
        val rejected = world.send("bad")
        world.answer()
        world.retry(rejected)
        assertEquals(Status.Rejected, world.outbox.status(rejected))
        world.retry("cmd-nobody")
        world.runClean(THREADS)
        assertEquals(2, world.sent.size)
    }
}

internal fun OutboxWorld.online() { connect(); THREADS.forEach(::synchronize) }

internal fun OutboxWorld.send(text: String, thread: String = A): String = requireNotNull(submit(SendMessage(thread, text)))

internal fun OutboxWorld.offline(steps: Int, step: Long = 1_000) = repeat(steps) { advance(step) }
