package dev.terncode.testing.session

import dev.terncode.testing.outbox.Reply
import dev.terncode.testing.outbox.SendMessage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Decision 011.8 where the clock runs by itself: a thread that streams neither delays nor hastens the next attempt to store. */
abstract class StoreRetrySuite(private val factory: EnvironmentFactory) {
    /** The row is stored, everything after it fails; the user looks at the thread. */
    private fun failing(seconds: Int, isStreaming: Boolean): SessionWorld {
        val world = SessionWorld(factory)
        world.threads[T] = WindowedThread(T, 50)
        world.open(T)
        world.connect()
        var stored = 0
        world.storeFails = { ++stored > 1 }
        world.environment.submit(SendMessage(T, "hello"))
        step(world, seconds, isStreaming)
        assertTrue(world.sent.isEmpty(), "it was sent although it could not be stored")
        return world
    }

    private fun step(world: SessionWorld, seconds: Int, isStreaming: Boolean) = repeat(seconds * 5) {
        if (isStreaming) world.flood(T, 1)
        world.clock.advance(200)
        world.settle()
    }

    private fun attempts(world: SessionWorld) = world.storeFailures.distinct().let { all -> all.map { it - all.first() } }

    @Test
    fun `the store is tried again at fixed times, however much is streamed meanwhile`() {
        val quiet = attempts(failing(60, isStreaming = false))
        val busy = attempts(failing(60, isStreaming = true))
        assertTrue(quiet.size in 3..20, "tried ${quiet.size} times in a minute: $quiet")
        assertEquals(quiet.size, busy.size, "$quiet alone, $busy while the thread streams")
        for ((one, other) in quiet.zip(busy)) assertTrue(kotlin.math.abs(one - other) <= 1_200, "$quiet alone, $busy while the thread streams")
    }

    @Test
    fun `it backs off and goes on`() {
        val all = attempts(failing(600, isStreaming = true))
        val waits = all.zipWithNext { a, b -> b - a }
        assertTrue(waits.size in 5..60, "$waits")
        assertTrue(waits.last() >= 4 * waits.first(), "$waits")
        assertTrue(waits.last() <= 121_200, "$waits")
    }

    @Test
    fun `when the store is well again it goes out by itself, while the thread streams`() {
        for (seconds in listOf(2, 60, 300)) {
            val world = failing(seconds, isStreaming = true)
            world.storeFails = { false }
            step(world, 125, isStreaming = true)
            assertEquals(1, world.sent.size, "after $seconds s")
        }
    }

    @Test
    fun `when the store is well again it goes out by itself, while nothing happens`() {
        for (seconds in listOf(2, 60, 300)) {
            val world = failing(seconds, isStreaming = false)
            world.storeFails = { false }
            world.pass(125)
            assertEquals(1, world.sent.size, "after $seconds s")
            world.environment.reply(world.sent.single().commandId, Reply.Accepted(500))
        }
    }

    private companion object {
        const val T = "thread-long"
    }
}
