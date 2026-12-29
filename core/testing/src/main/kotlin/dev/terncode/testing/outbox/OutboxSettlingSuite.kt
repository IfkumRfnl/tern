package dev.terncode.testing.outbox

import dev.terncode.testing.outbox.Fate.Busy
import dev.terncode.testing.outbox.Fate.Hangs
import dev.terncode.testing.outbox.Fate.NeverArrives
import dev.terncode.testing.outbox.Fate.RefusedEarly
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * T-0104e 2: a proof of absence is worth something only as long as the window it was found in, and nothing is called not
 * delivered before this connection has looked at the thread for half a minute: the kernel can hold the bytes of a socket that
 * died for as long as the outage lasted.
 */
abstract class OutboxSettlingSuite(private val factory: OutboxFactory) {
    private fun world(vararg fates: Fate) = OutboxWorld(factory, strict = true, third = true).also {
        it.fates += fates
        it.server.others(A, 60, from = it.serverNow - 7_200_000, step = 60_000)
        it.server.window[A] = 10
    }

    private fun OutboxWorld.status(id: String) = outbox.status(id)

    private fun OutboxWorld.flood(count: Int) = server.others(A, count, from = serverNow + 100, step = 10)

    private fun assertConfirmed(world: OutboxWorld, id: String) = assertTrue(world.status(id).let { it == null || it == Status.Confirmed }, "${world.status(id)}")

    private fun assertOpen(world: OutboxWorld, id: String, where: String) {
        assertEquals(Status.Unknown, world.status(id), where)
        assertFalse(world.discard(id), "$where: Discard")
    }

    /** Sent and lost, and a socket again after [seconds]. */
    private fun outage(seconds: Int): Pair<OutboxWorld, String> {
        val world = world(Hangs).apply { online() }
        val id = world.send("hello")
        world.disconnect()
        world.offline(seconds)
        world.online()
        return world to id
    }

    // An outage longer than two minutes, then the bytes of the old socket

    @Test
    fun `the bytes of the old socket may come after the first look-up of the new one`() {
        for (late in listOf(0L, 1_000L, 20_000L, 29_000L)) {
            val (world, id) = outage(150)
            assertOpen(world, id, "the first look-up")
            if (late > 0) world.advance(late)
            assertOpen(world, id, "$late ms after it")
            world.server.handle(world.sends(id).first().command)
            world.stream()
            assertConfirmed(world, id)
            assertEquals(1, world.sends(id).size)
            world.runClean(THREADS)
            assertEquals(1, world.server.runs.size)
        }
    }

    @Test
    fun `half a minute after the first look-up it is not delivered, by itself`() {
        val (world, id) = outage(150)
        repeat(29) {
            world.advance(1_000)
            assertEquals(Status.Unknown, world.status(id), "$it s")
        }
        world.advance(2_000)
        assertEquals(Status.NotDelivered, world.status(id))
        assertTrue(world.discard(id))
    }

    @Test
    fun `a second look-up on the same socket does not begin it again`() {
        val (world, id) = outage(150)
        repeat(3) {
            world.advance(10_500)
            world.synchronize(A)
        }
        assertEquals(Status.NotDelivered, world.status(id))
    }

    @Test
    fun `another connection does, and a restart`() {
        for (restart in listOf(false, true)) {
            val (world, id) = outage(150)
            repeat(4) {
                world.advance(20_000)
                if (restart) world.crash() else world.disconnect()
                world.online()
                assertOpen(world, id, "connection $it, restart $restart")
            }
            world.advance(31_000)
            assertEquals(Status.NotDelivered, world.status(id))
        }
    }

    @Test
    fun `on a connection that has looked long ago it is half a minute after the last send`() {
        val world = world(Busy, Busy, Busy).apply { online() }
        world.offline(60)
        val id = world.send("hello")
        repeat(3) {
            world.answer()
            world.serveWanted()
            world.advance(1_000)
        }
        assertEquals(3, world.sends(id).size)
        val last = world.sends(id).last().at
        while (world.now - last < 29_000) {
            assertOpen(world, id, "${world.now - last} ms after the last send")
            world.advance(1_000)
        }
        world.advance(2_000)
        assertEquals(Status.NotDelivered, world.status(id))
    }

    @Test
    fun `a 404 is a look-up like any other`() {
        val world = world(Hangs).apply { online() }
        val id = world.send("hello")
        world.delete(A)
        world.disconnect()
        world.offline(150)
        world.online()
        assertEquals(Status.Unknown, world.status(id))
        world.advance(31_000)
        assertEquals(Status.NotDelivered, world.status(id))
    }

    // A proof, then something else

    /** Overtaken, so that nothing more is sent; within its half minute the window shows that it is not there. */
    private fun proven(): Pair<OutboxWorld, String> {
        val world = world(Hangs).apply { online() }
        val id = world.send("hello")
        world.disconnect()
        world.send("next")
        world.advance(2_000)
        world.online()
        world.answer()
        world.stream()
        assertEquals(Status.Unknown, world.status(id))
        return world to id
    }

    /** It lands after all, and then so much else that the window does not show it. */
    private fun OutboxWorld.lands(id: String) {
        server.handle(sends(id).first().command)
        flood(30)
    }

    @Test
    fun `a proof does not outlive its connection`() {
        val (world, id) = proven()
        world.disconnect()
        world.lands(id)
        world.advance(40_000)
        world.online()
        assertOpen(world, id, "the window of the new connection does not reach back")
        world.offline(60)
        assertOpen(world, id, "a minute later")
        world.pageAll(A)
        assertConfirmed(world, id)
        assertEquals(1, world.server.runs.count { it.commandId == id })
    }

    @Test
    fun `nor its window`() {
        val (world, id) = proven()
        world.lands(id)
        // T3 sends a snapshot instead of so many events, on the same socket.
        world.synchronize(A)
        world.offline(60)
        assertOpen(world, id, "the window is another one")
        world.pageAll(A)
        assertConfirmed(world, id)
    }

    @Test
    fun `a rejected one is not taken back on the proof of an earlier connection`() {
        val world = world(RefusedEarly).apply { online() }
        val id = world.send("hello")
        world.answer()
        world.disconnect()
        world.online()
        world.disconnect()
        assertFalse(world.discard(id), "nobody can look now")
        world.lands(id)
        world.online()
        assertEquals(Status.Rejected, world.status(id))
        assertFalse(world.discard(id), "the window does not reach back any more")
        world.pageAll(A)
        assertConfirmed(world, id)
    }

    @Test
    fun `a proof that is still good is used`() {
        val world = world(NeverArrives).apply { online() }
        val id = world.send("hello")
        world.disconnect()
        world.send("next")
        world.online()
        world.advance(31_000)
        assertEquals(Status.NotDelivered, world.status(id))
    }
}
