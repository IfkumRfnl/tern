package dev.terncode.testing.session

import dev.terncode.testing.outbox.SendMessage
import dev.terncode.testing.outbox.Status
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

/** Decision 011.3 with streams that fail in every way: when the user may go on, and how often the thread is asked for meanwhile. */
abstract class SlowLookUpSuite(private val factory: EnvironmentFactory) {
    /** Sent, lost, two minutes later there is a socket, and from then on the stream fails. */
    private fun failing(trouble: (ValueSink) -> Unit): Pair<SessionWorld, String> {
        val world = SessionWorld(factory)
        world.threads[T] = WindowedThread(T, 10)
        world.flood(T, 5, from = world.clock.serverMillis() - 3_600_000)
        world.connect()
        val id = world.environment.submit(SendMessage(T, "hello"))
        world.disconnect()
        world.pass(130)
        world.threads.getValue(T).trouble = trouble
        world.connect()
        return world to id
    }

    private fun SessionWorld.status(id: String) = environment.status(id)

    /** Moments at which the thread was asked for; what comes within five seconds is one attempt. */
    private fun attempts(world: SessionWorld, from: Long): Int {
        var count = 0
        var last = Long.MIN_VALUE / 2
        for (at in world.lookUps.filter { it >= from }) if (at - last > 5_000) { count++; last = at }
        return count
    }

    private fun tests(body: (SessionWorld, String) -> Unit): List<DynamicTest> = TROUBLES.map { (name, trouble) ->
        DynamicTest.dynamicTest(name) { failing(trouble).let { (world, id) -> body(world, id) } }
    }

    @TestFactory
    fun `after half a minute of failures the user may go on, not before`() = tests { world, id ->
        world.pass(20)
        assertEquals(Status.Unknown, world.status(id))
        assertFalse(world.environment.discard(id), "after 20 s")
        world.pass(70)
        assertEquals(Status.Unknown, world.status(id), "nobody can know")
        assertTrue(world.environment.discard(id), "after 90 s")
        assertNull(world.status(id))
        assertEquals(1, world.sent.size)
    }

    @TestFactory
    fun `it is asked for once a minute as long as something is unknown`() = tests { world, id ->
        world.pass(180)
        val from = world.clock.nowMillis()
        world.pass(600)
        val count = attempts(world, from)
        assertTrue(count in 6..14, "$count attempts in ten minutes")
        assertEquals(Status.Unknown, world.status(id))
    }

    @TestFactory
    fun `what the server shows in the end is believed`() = tests { world, id ->
        world.arrives(T, world.sent.single().messageId!!)
        world.pass(300)
        world.threads.getValue(T).trouble = null
        world.pass(75)
        assertTrue(world.status(id).let { it == null || it == Status.Confirmed }, "${world.status(id)}")
        assertEquals(1, world.sent.size)
        assertTrue(world.openStreams.isEmpty(), "it left the thread open")
    }

    @TestFactory
    fun `when nothing is unknown any more it is not asked for`() = tests { world, id ->
        world.pass(120)
        assertTrue(world.environment.discard(id))
        world.pass(5)
        val from = world.clock.nowMillis()
        world.pass(300)
        assertEquals(0, attempts(world, from))
        assertTrue(world.openStreams.isEmpty())
    }

    @Test
    fun `an authorization refusal is enough at once, and not asked for in a hurry`() {
        val (world, id) = failing { it.unauthorized("The authenticated token is missing required scope: orchestration:read.") }
        world.pass(3)
        val from = world.clock.nowMillis()
        world.pass(300)
        assertTrue(attempts(world, from) <= 8, "${attempts(world, from)} attempts in five minutes")
        assertEquals(Status.Unknown, world.status(id))
        assertTrue(world.environment.discard(id))

        val (other, second) = failing { it.unauthorized("no") }
        other.pass(3)
        assertTrue(other.environment.discard(second), "after 3 s")
    }

    @Test
    fun `a thread that is gone is enough at once`() {
        val (world, id) = failing { }
        world.threads.getValue(T).isGone = true
        world.disconnect()
        world.connect()
        world.pass(3)
        assertTrue(world.environment.discard(id))
    }

    @Test
    fun `failures before a lost connection do not count`() {
        val (world, id) = failing(TROUBLES.getValue("busy"))
        world.pass(20)
        world.disconnect()
        world.pass(60)
        world.connect()
        world.pass(10)
        assertFalse(world.environment.discard(id), "30 s of failures, not together")
        world.pass(60)
        assertTrue(world.environment.discard(id))
    }

    private companion object {
        const val T = "thread-long"

        val TROUBLES: Map<String, (ValueSink) -> Unit> = mapOf(
            "busy" to { it.failed("The T3 Code server database is busy (SQLITE_BUSY). Wait a moment, then retry.") },
            "a stream that breaks" to { it.failed("Failed while streaming orchestration V2 thread thread-long") },
            "a snapshot that cannot be read" to { it.received(listOf("""{"kind":"snapshot","snapshotSequence":100,"projection":[]}""")) },
            "a frame that is cut off" to { it.received(listOf("""{"kind":"snapshot","snapshotSequence":100,"projection":{"thread":{"id":"thr""")) },
        )
    }
}
