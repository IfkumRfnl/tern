package dev.terncode.testing.outbox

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
    fun `an acknowledged message cannot be replaced`() {
        val world = world().apply { online() }
        val first = world.send("hello")
        world.answer()
        assertFalse(world.discard(first) && world.outbox.status(first) == null, "it has a receipt, so it arrived")
        world.runClean(THREADS)
        assertEquals(1, world.server.runs.size)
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
