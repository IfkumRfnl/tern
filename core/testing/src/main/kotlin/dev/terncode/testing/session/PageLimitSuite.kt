package dev.terncode.testing.session

import dev.terncode.testing.outbox.SendMessage
import dev.terncode.testing.outbox.Status
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** T-0104e 1: pages are as large as a window, and a connection that comes and goes must not ask for them again and again. */
abstract class PageLimitSuite(private val factory: EnvironmentFactory) {
    /** A message of which nothing can be proven, and a connection that lasts [seconds] each time, for [hours]. */
    private fun world(seconds: Int, hours: Int): SessionWorld {
        val world = SessionWorld(factory)
        world.threads[T] = WindowedThread(T, 10)
        world.flood(T, 60, from = world.clock.serverMillis() - 7_200_000, step = 60_000)
        world.connect()
        val id = world.environment.submit(SendMessage(T, "hello"))
        world.disconnect()
        world.flood(T, 3_000)
        world.pass(130)
        val end = world.clock.nowMillis() + hours * HOUR
        while (world.clock.nowMillis() < end) {
            world.connect()
            world.pass(seconds)
            world.disconnect()
            world.pass(2)
        }
        assertEquals(Status.Unknown, world.environment.status(id))
        return world
    }

    private fun assertLimited(world: SessionWorld, where: String) {
        val most = world.pages.maxOf { from -> world.pages.count { it in from until from + HOUR } }
        assertTrue(most in 5..60, "$where: $most pages in one hour")
    }

    @Test
    fun `a connection that comes and goes does not ask for more pages`() = assertLimited(world(seconds = 10, hours = 2), "ten seconds each")

    @Test
    fun `nor one that lasts a minute`() = assertLimited(world(seconds = 60, hours = 2), "a minute each")

    @Test
    fun `an hour later it goes on`() {
        val world = world(seconds = 10, hours = 3)
        val start = world.pages.first()
        for (hour in 0L..2L) assertTrue(world.pages.any { it - start in hour * HOUR until (hour + 1) * HOUR }, "none in hour $hour")
    }

    @Test
    fun `also on one connection that stays`() {
        val world = world(seconds = 7_200, hours = 2)
        assertLimited(world, "two hours")
        assertTrue(world.pages.count { it - world.pages.first() >= HOUR } >= 10, "${world.pages.size} pages")
    }

    private companion object {
        const val T = "thread-long"
        const val HOUR = 3_600_000L
    }
}
