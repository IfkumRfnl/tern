package dev.terncode.testing.outbox

import dev.terncode.testing.outbox.Fate.AnswerLost
import dev.terncode.testing.outbox.Fate.NeverArrives
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Decision 011.3: when a thread counts as one that cannot be looked up, so that the user may go on without knowing. How
 * often it is asked for meanwhile is in `SlowLookUpSuite`.
 */
abstract class OutboxFailedLookUpSuite(private val factory: OutboxFactory) {
    private fun world(vararg fates: Fate) = OutboxWorld(factory, strict = true, third = true).also { it.fates += fates }

    /** Sent, lost, and two minutes later there is a connection; nothing was looked up yet. */
    private fun expired(fate: Fate = NeverArrives): Pair<OutboxWorld, String> {
        val world = world(fate).apply { online() }
        val id = world.send("hello")
        world.disconnect()
        world.offline(130)
        world.connect()
        assertEquals(Status.Unknown, world.outbox.status(id))
        return world to id
    }

    /** For [seconds] every look-up fails, one every five seconds, the first at once. */
    private fun OutboxWorld.fail(seconds: Int) {
        failLookUp(A)
        repeat(seconds / 5) { advance(5_000); failLookUp(A) }
    }

    private fun assertOpen(world: OutboxWorld, id: String, where: String) {
        assertEquals(Status.Unknown, world.outbox.status(id), where)
        assertFalse(world.discard(id), where)
    }

    private fun assertFree(world: OutboxWorld, id: String, where: String) {
        assertEquals(Status.Unknown, world.outbox.status(id), "$where: nobody can know")
        assertTrue(world.discard(id), where)
        assertNull(world.outbox.status(id), where)
    }

    @Test
    fun `a look-up that fails is not one that cannot be had`() {
        val (world, id) = expired()
        world.failLookUp(A)
        assertOpen(world, id, "one failure")
        world.fail(25)
        assertOpen(world, id, "25 s of failures")
        world.fail(15)
        assertFree(world, id, "40 s of failures")
    }

    @Test
    fun `an authorization refusal is one at once`() {
        val (world, id) = expired()
        world.server.unreadable += A
        world.synchronize(A)
        assertFree(world, id, "refused")
    }

    @Test
    fun `an authorization refusal is one at once, also after failures`() {
        val (world, id) = expired()
        world.fail(5)
        world.server.unreadable += A
        world.synchronize(A)
        assertFree(world, id, "refused")
    }

    @Test
    fun `a thread that is gone needs no waiting`() {
        val (world, id) = expired()
        world.delete(A)
        world.synchronize(A)
        assertTrue(world.discard(id))
        assertNull(world.outbox.status(id))
    }

    @Test
    fun `time without a connection is not time of failures`() {
        val (world, id) = expired()
        world.fail(5)
        world.disconnect()
        world.offline(60)
        assertOpen(world, id, "offline")
        world.connect()
        assertOpen(world, id, "a new connection")
        world.failLookUp(A)
        assertOpen(world, id, "the first failure on it")
        world.fail(20)
        assertOpen(world, id, "20 s of failures on it")
        world.fail(20)
        assertFree(world, id, "40 s of failures on it")
    }

    @Test
    fun `a look-up that worked in between ends the failures`() {
        val (world, id) = expired()
        world.server.others(A, 60, from = world.serverNow - 60_000, step = 100)
        world.server.window[A] = 5
        world.fail(20)
        world.synchronize(A)
        assertOpen(world, id, "looked up, and the window does not reach back")
        world.fail(20)
        assertOpen(world, id, "20 s of failures after that")
        world.fail(20)
        assertFree(world, id, "40 s of failures after that")
    }

    @Test
    fun `a look-up that works in the end is believed`() {
        for (fate in listOf(NeverArrives, AnswerLost)) {
            val (world, id) = expired(fate)
            world.fail(60)
            assertEquals(Status.Unknown, world.outbox.status(id))
            world.synchronize(A)
            world.waitForTheEnd()
            assertTrue(world.outbox.status(id).let { if (fate == AnswerLost) it == null || it == Status.Confirmed else it == Status.NotDelivered }, "$fate: ${world.outbox.status(id)}")
        }
    }

    @Test
    fun `failures of another thread say nothing`() {
        val (world, id) = expired()
        world.synchronize(B)
        repeat(12) { world.failLookUp(B); world.advance(5_000) }
        assertOpen(world, id, "B failed for a minute")
    }

    @Test
    fun `failures alone do not say that it was not delivered`() {
        val (world, id) = expired(AnswerLost)
        world.fail(600)
        assertEquals(Status.Unknown, world.outbox.status(id))
        world.synchronize(A)
        assertTrue(world.outbox.status(id).let { it == null || it == Status.Confirmed })
        assertEquals(1, world.sends(id).size)
    }

    @Test
    fun `what was taken back without a look-up holds nothing up and is not sent`() {
        val (world, id) = expired()
        val next = world.send("next")
        world.fail(40)
        assertTrue(world.discard(id))
        world.runClean(THREADS)
        assertEquals(listOf(1, 1), listOf(id, next).map { world.sends(it).size })
    }

    @Test
    fun `a rejected command where nobody can look`() {
        val world = world(Fate.RefusedEarly).apply { online() }
        val id = world.send("hello")
        world.answer()
        world.disconnect()
        world.connect()
        world.fail(10)
        assertFalse(world.discard(id))
        world.fail(30)
        assertTrue(world.discard(id))
    }

    @Test
    fun `a restart starts the half minute again`() {
        val (world, id) = expired()
        world.fail(25)
        world.crash()
        world.connect()
        world.fail(10)
        assertOpen(world, id, "10 s of failures on this socket")
        world.fail(30)
        assertFree(world, id, "40 s of failures")
    }
}
