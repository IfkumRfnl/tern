package dev.terncode.testing.outbox

import dev.terncode.testing.outbox.Fate.AnswerLost
import dev.terncode.testing.outbox.Fate.Hangs
import dev.terncode.testing.outbox.Fate.NeverArrives
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Decision 011.1: the user may send the same message again, which is the identical command, and nothing else does it. */
abstract class OutboxSendAgainSuite(private val factory: OutboxFactory) {
    private val window = 10

    /** A thread with an hour of old messages; a look-up shows the newest ten. */
    private fun world(vararg fates: Fate) = OutboxWorld(factory, strict = true, third = true).also {
        it.fates += fates
        it.server.others(A, 60, from = it.serverNow - 7_200_000, step = 60_000)
        it.server.window[A] = window
    }

    private fun OutboxWorld.flood(count: Int) = server.others(A, count, from = serverNow + 100, step = 10)

    /** The user sends, the socket dies, [flood] messages of others follow, two minutes pass. */
    private fun lost(fate: Fate, flood: Int): Pair<OutboxWorld, String> {
        val world = world(fate).apply { online() }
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

    @Test
    fun `the user may send the same message again, which is the identical command`() {
        for (fate in listOf(NeverArrives, AnswerLost)) {
            val (world, id) = lost(fate, flood = 200)
            world.online()
            repeat(OutboxWorld.PAGES) { world.page(A) }
            world.sendAgain(id)
            assertEquals(2, world.sends(id).size, "$fate: it goes out at once, the thread was looked up")
            assertEquals(1, world.sends(id).map { it.command }.toSet().size)
            world.answer()
            assertTrue(world.status(id).let { it == null || it == Status.Acked || it == Status.Confirmed }, "$fate: ${world.status(id)}")
            world.runClean(THREADS)
            assertEquals(listOf(id), world.server.runs.map { it.commandId }, "$fate: one run")
        }
    }

    @Test
    fun `also a message that was overtaken`() {
        val (world, first) = lost(NeverArrives, flood = 200)
        val second = world.send("second")
        world.online()
        world.answer()
        world.stream()
        assertEquals(listOf(1, 1), listOf(first, second).map { world.sends(it).size })
        assertOpen(world, first, "overtaken")
        world.sendAgain(first)
        world.runClean(THREADS)
        assertEquals(2, world.sends(first).size)
        assertEquals(listOf(second, first), world.server.runs.map { it.commandId })
    }

    @Test
    fun `it waits for a connection and a look-up, and not for ever`() {
        val (world, id) = lost(NeverArrives, flood = 200)
        world.sendAgain(id)
        assertEquals(1, world.sends(id).size)
        world.connect()
        world.offline(5)
        assertEquals(1, world.sends(id).size, "the thread was not looked up")
        world.synchronize(A)
        assertEquals(2, world.sends(id).size)

        val (late, other) = lost(NeverArrives, flood = 200)
        late.sendAgain(other)
        late.offline(130)
        late.online()
        late.offline(5)
        assertEquals(1, late.sends(other).size, "two minutes after the tap")
        assertOpen(late, other, "two minutes after the tap")
        late.sendAgain(other)
        assertEquals(2, late.sends(other).size, "another tap")
    }

    @Test
    fun `a tap survives a restart`() {
        val (world, id) = lost(NeverArrives, flood = 200)
        world.sendAgain(id)
        world.crash()
        world.online()
        world.advance(1_000)
        assertEquals(2, world.sends(id).size)
    }

    @Test
    fun `it does nothing for a command that is not unknown`() {
        val world = OutboxWorld(factory, strict = true, third = true)
        val queued = world.send("one")
        world.sendAgain(queued)
        assertEquals(Status.Queued, world.status(queued))
        world.online()
        world.sendAgain(queued)
        world.answer()
        world.sendAgain(queued)
        world.stream()
        world.server.refuse += "bad"
        val rejected = world.send("bad")
        world.answer()
        world.sendAgain(rejected)
        assertEquals(Status.Rejected, world.status(rejected))
        world.fates += NeverArrives
        val lost = world.send("lost", B)
        world.offline(130)
        world.online()
        world.settled()
        assertEquals(Status.NotDelivered, world.status(lost))
        world.sendAgain(lost)
        world.sendAgain("cmd-nobody")
        world.runClean(THREADS)
        assertEquals(listOf(1, 1, 1), listOf(queued, rejected, lost).map { world.sends(it).size })
        assertEquals(Status.NotDelivered, world.status(lost))
    }

    @Test
    fun `a tap that cannot be stored changes nothing`() {
        val (world, id) = lost(NeverArrives, flood = 200)
        world.online()
        world.disk.fails = { true }
        world.sendAgain(id)
        assertEquals(1, world.refusals)
        assertOpen(world, id, "the store fails")
        world.disk.fails = { false }
        assertEquals(1, world.sends(id).size)
        world.sendAgain(id)
        assertEquals(2, world.sends(id).size)
    }

    @Test
    fun `retry is not send again`() {
        val (world, id) = lost(NeverArrives, flood = 200)
        world.online()
        world.retry(id)
        world.runClean(THREADS)
        assertEquals(1, world.sends(id).size)
        assertEquals(Status.Unknown, world.status(id))
    }

    @Test
    fun `what hangs on the same socket is not sent again by a tap`() {
        val world = world(Hangs).apply { online() }
        val id = world.send("hello")
        world.sendAgain(id)
        assertEquals(1, world.sends(id).size)
        assertEquals(Status.InFlight, world.status(id))
    }
}
