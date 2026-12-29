package dev.terncode.testing.outbox

import dev.terncode.testing.outbox.Fate.AnswerLost
import dev.terncode.testing.outbox.Fate.NeverArrives
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Decision 011.1: absence in a bounded window proves nothing. T3 shows the newest rows of a thread only (10 turns or 75 rows,
 * `threadHistoryPaging.ts` `THREAD_HISTORY_PAGE_POLICY`); the rest comes in pages. The same with the pages of the wire is
 * in `LookUpPagesSuite`.
 */
abstract class OutboxWindowSuite(private val factory: OutboxFactory) {
    private val window = 10

    /** A thread with an hour of old messages; a look-up shows the newest ten. */
    private fun world(vararg fates: Fate, skew: Long = 0) = OutboxWorld(factory, strict = true, third = true).also {
        it.skew = skew
        it.fates += fates
        it.server.others(A, 60, from = it.serverNow - 7_200_000, step = 60_000)
        it.server.window[A] = window
    }

    private fun OutboxWorld.flood(count: Int) = server.others(A, count, from = serverNow + 100, step = 10)

    /** The user sends, the socket dies, [flood] messages of others follow, two minutes pass. */
    private fun lost(fate: Fate, flood: Int, skew: Long = 0): Pair<OutboxWorld, String> {
        val world = world(fate, skew = skew).apply { online() }
        val id = world.send("hello")
        world.disconnect()
        world.flood(flood)
        world.offline(130)
        return world to id
    }

    private fun OutboxWorld.status(id: String) = outbox.status(id)

    private fun assertOpen(world: OutboxWorld, id: String, where: String) {
        assertEquals(Status.Unknown, world.status(id), where)
        assertFalse(world.discard(id), "$where: Discard and Edit")
        assertEquals(Status.Unknown, world.status(id), "$where, after Discard was refused")
    }

    private fun assertConfirmed(world: OutboxWorld, id: String) = assertTrue(world.status(id).let { it == null || it == Status.Confirmed }, "${world.status(id)}")

    @Test
    fun `what a short window does not show may have arrived`() {
        val (world, id) = lost(NeverArrives, flood = 30)
        world.online()
        assertOpen(world, id, "after the look-up")
        world.offline(90)
        assertOpen(world, id, "much later")
        world.disconnect()
        world.online()
        assertOpen(world, id, "after another look-up")
        world.crash()
        world.online()
        assertOpen(world, id, "after a restart and a look-up")
        assertEquals(1, world.sends(id).size, "never again by itself after two minutes")
    }

    @Test
    fun `a window that reaches back past the first send proves it, also after a restart`() {
        for (restart in listOf(false, true)) {
            val (world, id) = lost(NeverArrives, flood = 5)
            if (restart) world.crash()
            world.online()
            world.waitForTheEnd()
            assertEquals(Status.NotDelivered, world.status(id))
            assertTrue(world.discard(id))
            assertNull(world.status(id))
        }
    }

    @Test
    fun `pages of history are followed until they reach back past the first send`() {
        val (world, id) = lost(NeverArrives, flood = 25)
        world.online()
        assertOpen(world, id, "the window")
        assertTrue(world.page(A))
        assertOpen(world, id, "one page")
        assertTrue(world.page(A))
        world.settled()
        assertEquals(Status.NotDelivered, world.status(id), "two pages: thirty rows, five of them older than the send")
        assertTrue(world.discard(id))
    }

    @Test
    fun `the whole history proves it whatever the clocks say`() {
        val world = OutboxWorld(factory, strict = true, third = true)
        world.server.window[A] = window
        world.server.others(A, 12)
        world.fates += NeverArrives
        world.online()
        val id = world.send("hello")
        world.disconnect()
        world.flood(30)
        world.offline(130)
        world.online()
        world.pageAll(A)
        world.settled()
        assertEquals(Status.NotDelivered, world.status(id))
    }

    @Test
    fun `a message that a page shows is confirmed, and nothing went out again`() {
        val (world, id) = lost(AnswerLost, flood = 25)
        world.online()
        assertEquals(Status.Unknown, world.status(id), "it arrived, and the window does not show it")
        world.pageAll(A)
        assertConfirmed(world, id)
        assertEquals(1, world.sends(id).size)
        assertEquals(1, world.server.runs.size)
    }

    @Test
    fun `when five pages are not enough it stays unknown, and holds nothing up`() {
        val (world, id) = lost(NeverArrives, flood = 200)
        world.online()
        repeat(OutboxWorld.PAGES) { assertTrue(world.page(A)) }
        assertFalse(world.page(A))
        assertOpen(world, id, "after five pages")
        val next = world.send("next")
        val other = world.send("other", B)
        world.runClean(THREADS)
        assertEquals(Status.Unknown, world.status(id))
        assertEquals(listOf(1, 1, 1), listOf(id, next, other).map { world.sends(it).size })
    }

    @Test
    fun `it must reach back past the first send, not the last`() {
        val world = world(NeverArrives, NeverArrives, NeverArrives).apply { online() }
        val id = world.send("hello")
        world.flood(30)
        for (round in 1..2) {
            world.offline(40)
            world.online()
        }
        world.offline(60)
        world.online()
        world.waitForTheEnd()
        assertOpen(world, id, "${world.sends(id).size} sends, and the rows are of the time after the first")
    }

    /** The phone's clock may be wrong by any amount, and the rows carry the server's time. */
    @Test
    fun `clocks that differ do not make a short window reach further`() {
        for (skew in listOf(-3_600_000L, -600_000L, -60_000L, 60_000L, 600_000L)) {
            val (world, id) = lost(NeverArrives, flood = 30, skew = skew)
            world.online()
            world.waitForTheEnd()
            assertOpen(world, id, "the server's clock is $skew ms ahead")
        }
    }

    @Test
    fun `clocks that differ do not hide that a window reaches back`() {
        for (skew in listOf(-600_000L, 600_000L)) {
            val (world, id) = lost(NeverArrives, flood = 5, skew = skew)
            world.online()
            world.waitForTheEnd()
            assertEquals(Status.NotDelivered, world.status(id), "the server's clock is $skew ms ahead")
        }
    }

    @Test
    fun `a request that still waits was not answered, however little is shown`() {
        val world = world(NeverArrives)
        world.server.pending[A] = mutableSetOf("request-1", "request-2")
        world.online()
        val id = requireNotNull(world.submit(AnswerRequest(A, "request-1", "accept")))
        world.flood(30)
        world.offline(130)
        world.online()
        world.settled()
        assertEquals(Status.NotDelivered, world.status(id))
        world.server.answerElsewhere(A, "request-1")
        world.stream()
        assertEquals(Status.AnsweredElsewhere, world.status(id))
    }

    @Test
    fun `an acknowledged message that is not shown is not called lost`() {
        val world = world().apply { online() }
        val id = world.send("hello")
        world.disconnect()
        world.answerLate()
        world.flood(300)
        world.online()
        world.runClean(THREADS)
        assertEquals(Status.Acked, world.status(id))
        assertEquals(1, world.sends(id).size)
    }
}
