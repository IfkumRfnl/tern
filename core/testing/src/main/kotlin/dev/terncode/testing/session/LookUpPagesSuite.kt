package dev.terncode.testing.session

import dev.terncode.testing.outbox.CreateThread
import dev.terncode.testing.outbox.Reply
import dev.terncode.testing.outbox.SendMessage
import dev.terncode.testing.outbox.Status
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Decision 011.1 and 011.7 with the values and the pages of the wire: the environment pages back by itself, five pages at most. */
abstract class LookUpPagesSuite(private val factory: EnvironmentFactory) {
    /** An hour of old messages; the server shows the newest ten. */
    private fun world(old: Int = 60, skew: Long = 0): SessionWorld {
        val world = SessionWorld(factory)
        world.clock.skew = skew
        world.threads[T] = WindowedThread(T, 10)
        world.flood(T, old, from = world.clock.serverMillis() - 7_200_000, step = 60_000)
        return world
    }

    private val SessionWorld.thread get() = threads.getValue(T) as WindowedThread

    private fun SessionWorld.status(id: String) = environment.status(id)

    /** The user sends, the socket dies, [flood] messages of others follow, two minutes pass, and there is a socket again. */
    private fun lost(arrives: Boolean, flood: Int, old: Int = 60, skew: Long = 0, hasPages: Boolean = true): Pair<SessionWorld, String> {
        val world = world(old, skew)
        world.connect()
        val id = world.environment.submit(SendMessage(T, "hello"))
        if (arrives) world.arrives(T, world.sent.single().messageId!!)
        world.disconnect()
        world.flood(T, flood)
        world.pass(130)
        world.thread.hasPages = hasPages
        assertEquals(Status.Unknown, world.status(id))
        world.connect()
        return world to id
    }

    private fun assertOpen(world: SessionWorld, id: String, where: String) {
        assertEquals(Status.Unknown, world.status(id), where)
        assertFalse(world.environment.discard(id), where)
        assertEquals(1, world.sent.size, "$where: never again by itself after two minutes")
    }

    @Test
    fun `a window that does not reach back is paged until it does`() {
        val (world, id) = lost(arrives = false, flood = 25)
        world.pass(40)
        assertEquals(Status.NotDelivered, world.status(id))
        assertTrue(world.pages.size in 1..5, "${world.pages.size} pages")
        assertEquals(1, world.sent.size)
        assertTrue(world.environment.discard(id))
    }

    @Test
    fun `a message that a page shows is confirmed`() {
        val (world, id) = lost(arrives = true, flood = 25)
        world.pass(40)
        assertTrue(world.status(id).let { it == null || it == Status.Confirmed }, "${world.status(id)}")
        assertEquals(1, world.sent.size)
    }

    @Test
    fun `at most five pages, and again on the next connection`() {
        val (world, id) = lost(arrives = false, flood = 300)
        world.pass(45)
        assertTrue(world.pages.size in 1..5, "${world.pages.size} pages")
        assertOpen(world, id, "five pages did not reach back")
        val pages = world.pages.size
        world.disconnect()
        world.pass(10)
        world.connect()
        world.pass(10)
        assertTrue(world.pages.size in pages + 1..pages + 5, "${world.pages.size - pages} pages on the next connection")
        assertOpen(world, id, "nor did the next")
    }

    @Test
    fun `history that cannot be had proves nothing, and is not asked for again and again`() {
        val (world, id) = lost(arrives = true, flood = 25, hasPages = false)
        world.pass(45)
        assertOpen(world, id, "no page")
        assertTrue(world.pages.size <= 12, "asked ${world.pages.size} times in 45 s")
    }

    @Test
    fun `a short thread is shown whole and needs no page`() {
        val (world, id) = lost(arrives = false, flood = 2, old = 3)
        world.pass(40)
        assertEquals(Status.NotDelivered, world.status(id))
        assertEquals(0, world.pages.size)
    }

    @Test
    fun `a window that reaches back needs no page`() {
        val (world, id) = lost(arrives = false, flood = 4)
        world.pass(40)
        assertEquals(Status.NotDelivered, world.status(id))
    }

    @Test
    fun `clocks that differ do not make a window reach further`() {
        for (skew in listOf(-3_600_000L, -60_000L, 600_000L)) {
            val (world, id) = lost(arrives = false, flood = 30, skew = skew, hasPages = false)
            world.pass(45)
            assertOpen(world, id, "the server's clock is $skew ms ahead")
        }
    }

    @Test
    fun `nothing is paged where nothing is uncertain`() {
        val world = world()
        val open = world.open(T)
        world.connect()
        val id = world.environment.submit(SendMessage(T, "hello"))
        world.arrives(T, world.sent.single().messageId!!)
        world.environment.reply(id, Reply.Accepted(300))
        world.flood(T, 20)
        world.pass(130)
        world.disconnect()
        world.connect()
        world.pass(60)
        open.close()
        assertEquals(0, world.pages.size)
    }

    @Test
    fun `the same message again is the identical command`() {
        val (world, id) = lost(arrives = true, flood = 300)
        world.pass(45)
        assertOpen(world, id, "five pages")
        world.environment.sendAgain(id)
        world.pass(5)
        assertEquals(2, world.sent.size)
        assertEquals(1, world.sent.toSet().size)
        world.environment.reply(id, Reply.Accepted(400))
        world.pass(60)
        assertTrue(world.status(id).let { it == null || it == Status.Acked || it == Status.Confirmed }, "${world.status(id)}")
        assertEquals(2, world.sent.size)
    }

    @Test
    fun `a restart asks again`() {
        val (world, id) = lost(arrives = false, flood = 25, hasPages = false)
        world.pass(45)
        world.thread.hasPages = true
        world.start()
        world.connect()
        world.pass(45)
        assertEquals(Status.NotDelivered, world.status(id))
    }

    // A created thread

    private fun created(isThere: Boolean): Pair<SessionWorld, String> {
        val world = SessionWorld(factory)
        world.threads[T] = WindowedThread(T, 10).apply { isGone = true }
        world.connect()
        val id = world.environment.create(CreateThread(T, "A new thread"))
        world.disconnect()
        world.threads.getValue(T).isGone = !isThere
        world.pass(130)
        assertEquals(Status.Unknown, world.status(id))
        world.connect()
        world.pass(40)
        return world to id
    }

    @Test
    fun `a thread that is there proves its create command, and is left again`() {
        val (world, id) = created(isThere = true)
        assertTrue(world.status(id).let { it == null || it == Status.Confirmed }, "${world.status(id)}")
        assertEquals(1, world.sent.size)
        assertTrue(world.openStreams.isEmpty())
    }

    @Test
    fun `a thread that is not there does not`() {
        val (world, id) = created(isThere = false)
        assertEquals(Status.NotDelivered, world.status(id))
        assertTrue(world.environment.discard(id))
        assertNull(world.status(id))
    }

    private companion object {
        const val T = "thread-long"
    }
}
