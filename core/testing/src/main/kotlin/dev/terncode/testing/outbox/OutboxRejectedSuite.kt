package dev.terncode.testing.outbox

import dev.terncode.testing.outbox.Fate.RefusedEarly
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Decision 011.2: Discard or Edit of a rejected command that was sent needs a look-up after the refusal, as far back as 011.1 asks. */
abstract class OutboxRejectedSuite(private val factory: OutboxFactory) {
    private fun world(vararg fates: Fate) = OutboxWorld(factory, strict = true, third = true).also { it.fates += fates }

    private fun OutboxWorld.status(id: String) = outbox.status(id)

    private fun OutboxWorld.reconnect() { disconnect(); online() }

    private fun rejected(fate: Fate = RefusedEarly): Pair<OutboxWorld, String> {
        val world = world(fate).apply { online() }
        val id = world.send("hello")
        world.answer()
        assertEquals(Status.Rejected, world.status(id))
        return world to id
    }

    @Test
    fun `what was rejected is taken back only after a look-up after the refusal`() {
        val (world, id) = rejected()
        assertFalse(world.discard(id), "the look-up was before the refusal")
        assertEquals(Status.Rejected, world.status(id))
        world.reconnect()
        assertTrue(world.discard(id))
        assertNull(world.status(id))
        world.crash()
        assertNull(world.status(id))
    }

    @Test
    fun `a stream that goes on is no look-up`() {
        val (world, id) = rejected()
        world.server.others(A, 1)
        world.stream()
        assertFalse(world.discard(id), "what the server did before the refusal may still be on its way")
        world.server.others(B, 1)
        world.synchronize(B)
        assertFalse(world.discard(id), "another thread")
        world.disconnect()
        assertFalse(world.discard(id), "offline")
    }

    @Test
    fun `nor is a window that does not reach back`() {
        val world = world(RefusedEarly)
        world.server.others(A, 60, from = world.serverNow - 7_200_000, step = 60_000)
        world.server.window[A] = 10
        world.online()
        val id = world.send("hello")
        world.answer()
        world.server.others(A, 25, from = world.serverNow + 100)
        world.advance(1_000)
        world.reconnect()
        assertFalse(world.discard(id), "ten rows, all after the send")
        world.pageAll(A)
        assertTrue(world.discard(id))
    }

    @Test
    fun `a restart forgets that it was looked up, not that it was rejected`() {
        val (world, id) = rejected()
        world.crash()
        assertEquals(Status.Rejected, world.status(id))
        assertFalse(world.discard(id))
        world.online()
        assertTrue(world.discard(id))
    }

    @Test
    fun `what is edited goes out under its own id, after the look-up`() {
        val (world, first) = rejected()
        assertFalse(world.discard(first))
        world.reconnect()
        assertTrue(world.discard(first))
        val second = requireNotNull(world.submit(SendMessage(A, "hello, edited", replaces = first)))
        world.runClean(THREADS)
        assertEquals(listOf(second), world.server.runs.map { it.commandId })
    }
}
