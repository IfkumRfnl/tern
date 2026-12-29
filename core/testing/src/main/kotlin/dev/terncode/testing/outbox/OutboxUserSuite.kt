package dev.terncode.testing.outbox

import dev.terncode.testing.outbox.Fate.AnswerLost
import dev.terncode.testing.outbox.Fate.Hangs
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
    fun `the user sent something else in the thread, so the uncertain message stops`() {
        val world = world(NeverArrives).apply { online() }
        val first = world.send("first")
        val second = world.send("second")
        world.runClean(THREADS)
        assertEquals(1, world.sends(first).size)
        assertEquals(Status.NotDelivered, world.outbox.status(first))
        assertEquals(listOf("second"), world.server.runs.map { run -> if ("second" in run.payload) "second" else "first" })
        assertEquals(1, world.sends(second).size)
    }

    @Test
    fun `something else in another thread does not stop it`() {
        val world = world(NeverArrives).apply { online() }
        val first = world.send("first", A)
        world.send("second", B)
        world.runClean(THREADS)
        assertEquals(2, world.sends(first).size)
    }

    @Test
    fun `an overtaken message that did arrive is confirmed, not marked`() {
        val world = world(AnswerLost).apply { online() }
        val first = world.send("first")
        world.send("second")
        world.runClean(THREADS)
        assertEquals(1, world.sends(first).size)
        assertEquals(2, world.server.runs.size)
    }

    @Test
    fun `retry sends the identical command under its old id`() {
        val world = world(NeverArrives, NeverArrives, NeverArrives).apply { online() }
        val id = world.send("hello")
        repeat(10) { world.online(); world.advance(2_000) }
        world.waitForTheEnd()
        assertEquals(Status.NotDelivered, world.outbox.status(id))
        world.advance(600_000)
        world.retry(id)
        world.runClean(THREADS)
        assertEquals(1, world.sends(id).map { it.command }.toSet().size)
        assertEquals(1, world.server.runs.size)
        assertEquals(setOf(id), world.sent.map { it.command.commandId }.toSet())
    }

    @Test
    fun `a late effect confirms a message that was given up`() {
        val world = world(Hangs).apply { online() }
        val id = world.send("hello")
        val command = world.sends(id).single().command
        world.disconnect()
        world.advance(OutboxWorld.WINDOW + 1)
        world.online()
        world.settled()
        assertEquals(Status.NotDelivered, world.outbox.status(id))
        world.server.handle(command)
        world.stream()
        assertTrue(world.outbox.status(id).let { it == null || it == Status.Confirmed })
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

    @Test
    fun `the window and the count survive a restart`() {
        val world = world(NeverArrives, NeverArrives, NeverArrives, NeverArrives, NeverArrives).apply { online() }
        val id = world.send("hello")
        world.online()
        assertEquals(2, world.sends(id).size)
        world.crashNow()
        repeat(5) { world.online(); world.advance(1_000) }
        world.waitForTheEnd()
        assertEquals(OutboxWorld.MAX_SENDS, world.sends(id).size)
        assertEquals(Status.NotDelivered, world.outbox.status(id))
        val late = world(NeverArrives).apply { online() }
        val other = late.send("hello")
        late.crashNow()
        late.advance(OutboxWorld.WINDOW + 1)
        late.online()
        late.settled()
        assertEquals(1, late.sends(other).size)
        assertEquals(Status.NotDelivered, late.outbox.status(other))
    }

    @Test
    fun `a restart after a send treats the command as uncertain`() {
        val world = world(Hangs).apply { online() }
        val id = world.send("hello")
        val command = world.sends(id).single().command
        world.crashNow()
        world.connect()
        world.advance(1_000)
        assertEquals(1, world.sends(id).size, "not before the thread is synchronized")
        world.server.handle(command)
        world.runClean(THREADS)
        assertEquals(1, world.sends(id).size)
    }

    /** The next write or send ends the process; a submit in a thread nobody looks at brings it about. */
    private fun OutboxWorld.crashNow() {
        crashAt = crashPoints.size
        submit(SendMessage(C, "ends the process"))
        check(crashes > 0) { "the outbox wrote nothing on submit" }
        crashAt = -1
    }
}
