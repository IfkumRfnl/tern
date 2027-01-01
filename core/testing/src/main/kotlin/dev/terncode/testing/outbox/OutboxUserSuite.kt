package dev.terncode.testing.outbox

import dev.terncode.testing.outbox.Fate.AnswerLost
import dev.terncode.testing.outbox.Fate.NeverArrives
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Continues [OutboxRulesSuite]: what the user does meanwhile, refusals and restarts. */
abstract class OutboxUserSuite(private val factory: OutboxFactory) {
    private fun world(vararg fates: Fate) = OutboxWorld(factory).also { it.fates += fates }

    private fun OutboxWorld.online() { connect(); THREADS.forEach(::synchronize) }

    private fun OutboxWorld.send(text: String, thread: String = A): String = requireNotNull(submit(SendMessage(thread, text)))

    private fun OutboxWorld.reconnect() { disconnect(); advance(500); online() }

    @Test
    fun `something else in another thread does not stop it`() {
        val world = world(NeverArrives).apply { online() }
        val first = world.send("first", A)
        world.send("second", B)
        world.runClean(THREADS)
        assertEquals(2, world.sends(first).size)
    }

    @Test
    fun `the same text twice is two messages with their own ids`() {
        val world = world().apply { online() }
        val first = world.send("hello")
        world.answer()
        world.stream()
        val second = world.send("hello")
        world.runClean(THREADS)
        assertNotEquals(first, second)
        assertEquals(2, world.server.runs.map { it.messageId }.toSet().size)
    }

    @Test
    fun `an edited text never goes out under the old command id`() {
        val world = world(AnswerLost).apply { online() }
        val first = world.send("old text")
        val second = world.send("new text")
        world.runClean(THREADS)
        assertNotEquals(first, second)
        assertTrue(world.server.runs.any { "new text" in it.payload }, "the server ignores new text under a known command id")
    }

    @Test
    fun `a refused command is rejected, never sent again, and does not block the next`() {
        val world = world().apply { online() }
        world.server.refuse += "bad"
        val bad = world.send("bad")
        val good = world.send("good")
        world.runClean(THREADS)
        assertEquals(Status.Rejected, world.outbox.status(bad))
        assertEquals(1, world.sends(bad).size)
        assertEquals(1, world.sends(good).size)
    }

    @Test
    fun `an acknowledged command is not sent again after a reconnect`() {
        val world = world().apply { online() }
        val id = world.send("hello")
        world.answer()
        world.reconnect()
        world.runClean(THREADS)
        assertEquals(1, world.sends(id).size)
    }
}
