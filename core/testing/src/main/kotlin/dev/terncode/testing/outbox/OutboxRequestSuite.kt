package dev.terncode.testing.outbox

import dev.terncode.testing.outbox.Fate.AnswerLost
import dev.terncode.testing.outbox.Fate.Hangs
import dev.terncode.testing.outbox.Fate.NeverArrives
import dev.terncode.testing.outbox.OutboxWorld.Companion.DAY
import dev.terncode.testing.outbox.OutboxWorld.Companion.WINDOW
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Decision 008.5, answers to requests that someone else answered, and 008.12, what is too old to be sent. */
abstract class OutboxRequestSuite(private val factory: OutboxFactory) {
    private fun world(vararg fates: Fate) = OutboxWorld(factory, strict = true).also {
        it.fates += fates
        it.server.pending[A] = mutableSetOf("request-1", "request-2")
    }

    private fun OutboxWorld.accept(request: String = "request-1"): String = requireNotNull(submit(AnswerRequest(A, request, "accept")))

    private fun OutboxWorld.status(id: String) = outbox.status(id)

    /** Confirmed commands may be forgotten. */
    private fun assertConfirmed(world: OutboxWorld, id: String) = assertTrue(world.status(id).let { it == null || it == Status.Confirmed }, "${world.status(id)}")

    @Test
    fun `an approval that was declined elsewhere while ours waited is not sent and not confirmed`() {
        val world = world()
        val id = world.accept()
        world.server.answerElsewhere(A, "request-1")
        world.online()
        world.runClean(THREADS)
        assertTrue(world.status(id) in setOf(Status.AnsweredElsewhere, Status.Rejected), "${world.status(id)}")
        assertTrue(world.server.runs.isEmpty())
        if (world.sends(id).isEmpty()) assertEquals(Status.AnsweredElsewhere, world.status(id))
    }

    @Test
    fun `an approval that was declined elsewhere after ours was lost`() {
        for (restart in listOf(false, true)) {
            val world = world(NeverArrives).apply { online() }
            val id = world.accept()
            world.server.answerElsewhere(A, "request-1")
            if (restart) world.crash()
            world.online()
            assertEquals(Status.AnsweredElsewhere, world.status(id))
            world.runClean(THREADS)
            assertEquals(Status.AnsweredElsewhere, world.status(id))
            assertEquals(1, world.sends(id).size)
        }
    }

    @Test
    fun `an approval that was declined elsewhere while ours was given up`() {
        val world = world(NeverArrives).apply { online() }
        val id = world.accept()
        world.offline(130)
        world.server.answerElsewhere(A, "request-1")
        world.online()
        assertEquals(Status.AnsweredElsewhere, world.status(id))
    }

    @Test
    fun `an approval that was declined elsewhere and refused for us is not confirmed`() {
        val world = world(Hangs).apply { online() }
        val id = world.accept()
        world.server.answerElsewhere(A, "request-1")
        world.stream()
        world.reply(id, world.server.handle(world.sends(id).single().command))
        world.runClean(THREADS)
        assertTrue(world.status(id) in setOf(Status.AnsweredElsewhere, Status.Rejected), "${world.status(id)}")
    }

    @Test
    fun `our own answer whose acknowledgement is lost is not confirmed, the request just waits no longer`() {
        val world = world(AnswerLost).apply { online() }
        val id = world.accept()
        world.runClean(THREADS)
        assertEquals(Status.AnsweredElsewhere, world.status(id))
        assertEquals(1, world.sends(id).size)
    }

    @Test
    fun `acknowledged and gone is confirmed, in either order`() {
        for (eventFirst in listOf(false, true)) {
            val world = world().apply { online() }
            val id = world.accept()
            if (eventFirst) {
                world.stream()
                assertEquals(Status.InFlight, world.status(id), "our own reply is still under way")
            }
            world.answer()
            if (!eventFirst) assertEquals(Status.Acked, world.status(id))
            world.stream()
            assertConfirmed(world, id)
            world.runClean(THREADS)
        }
    }

    @Test
    fun `a late acknowledgement confirms what was called answered elsewhere`() {
        val world = world(AnswerLost).apply { online() }
        val id = world.accept()
        world.online()
        assertEquals(Status.AnsweredElsewhere, world.status(id))
        world.answerLate()
        assertConfirmed(world, id)
    }

    @Test
    fun `answered elsewhere survives a restart, holds nothing up, is not sent by retry and can be discarded`() {
        val world = world(NeverArrives).apply { online() }
        val id = world.accept()
        world.server.answerElsewhere(A, "request-1")
        world.online()
        world.crash()
        world.online()
        assertEquals(Status.AnsweredElsewhere, world.status(id))
        world.retry(id)
        val next = world.send("next")
        world.runClean(THREADS)
        assertEquals(listOf(1, 1), listOf(id, next).map { world.sends(it).size })
        assertTrue(world.discard(id))
        assertNull(world.status(id))
    }

    @Test
    fun `the second answer to one request is not confirmed by the first`() {
        val world = world(Hangs).apply { online() }
        val first = world.accept()
        val second = world.accept()
        world.reply(first, world.server.handle(world.sends(first).single().command))
        world.stream()
        world.runClean(THREADS)
        assertConfirmed(world, first)
        assertTrue(world.status(second) in setOf(Status.AnsweredElsewhere, Status.Rejected), "${world.status(second)}")
    }

    // Age

    private fun OutboxWorld.stopRun(): String = requireNotNull(stop(StopRun(A, "run-1")))

    @Test
    fun `an answer or a Stop that was never sent is not sent any more after two minutes`() {
        for (isStop in listOf(false, true)) for (restart in listOf(false, true)) {
            val world = world()
            val id = if (isStop) world.stopRun() else world.accept()
            world.advance(WINDOW - 1_000)
            assertEquals(Status.Queued, world.status(id))
            if (restart) world.crash()
            world.advance(1_001)
            assertEquals(Status.NotSent, world.status(id))
            world.retry(id)
            world.runClean(THREADS)
            assertEquals(0, world.sent.size)
            assertEquals(Status.NotSent, world.status(id))
            assertTrue(world.discard(id))
        }
    }

    @Test
    fun `an answer or a Stop of less than two minutes goes out, once`() {
        for (isStop in listOf(false, true)) {
            val world = world()
            val id = if (isStop) world.stopRun() else world.accept()
            world.advance(WINDOW - 1_000)
            world.online()
            world.runClean(THREADS)
            assertEquals(1, world.sends(id).size)
        }
    }

    @Test
    fun `a process that was frozen does not send what became too old meanwhile`() {
        val world = world()
        val ids = listOf(world.accept(), world.stopRun())
        world.now += WINDOW + 1
        world.online()
        world.advance(1_000)
        assertEquals(0, world.sent.size)
        assertEquals(listOf(Status.NotSent, Status.NotSent), ids.map { world.status(it) })
    }

    @Test
    fun `an answer that waits behind another command grows old too`() {
        val world = world(Hangs).apply { online() }
        world.send("first")
        val id = world.accept()
        world.offline(130)
        assertEquals(Status.NotSent, world.status(id))
        world.runClean(THREADS)
        assertEquals(0, world.sends(id).size)
    }

    @Test
    fun `an answer that was sent is never called not sent`() {
        val world = world(NeverArrives).apply { online() }
        val id = world.accept()
        world.offline(130)
        assertEquals(Status.Unknown, world.status(id))
        world.online()
        world.settled()
        assertEquals(Status.NotDelivered, world.status(id))
    }

    @Test
    fun `a message that was never sent is sent by itself for a day`() {
        val world = world()
        val id = world.send("hello")
        world.offline(24, step = 3_590_000)
        world.crash()
        world.offline(1)
        world.runClean(THREADS)
        assertEquals(1, world.sends(id).size)
    }

    @Test
    fun `an older message waits for the user's tap, which sends it under its old id`() {
        for (restart in listOf(false, true)) {
            val world = world()
            val id = world.send("hello")
            if (restart) world.crash()
            world.now += DAY + 1
            world.online()
            world.runClean(THREADS)
            assertEquals(Status.NotSent, world.status(id))
            assertEquals(0, world.sent.size)
            world.disconnect()
            world.retry(id)
            world.offline(60)
            world.runClean(THREADS)
            assertEquals(listOf(id), world.server.runs.map { it.commandId })
        }
    }

    @Test
    fun `an older message holds nothing up and can be discarded`() {
        val world = world()
        val old = world.send("old")
        world.advance(DAY + 1)
        assertEquals(Status.NotSent, world.status(old), "the user must see it without a connection")
        val next = world.send("next")
        world.runClean(THREADS)
        assertEquals(listOf(next), world.server.runs.map { it.commandId })
        assertTrue(world.discard(old))
        assertNull(world.status(old))
    }

    @Test
    fun `the two minutes of a message start with its first send, however long it waited`() {
        val world = world(NeverArrives)
        val id = world.send("hello")
        world.advance(3_600_000)
        world.online()
        world.advance(30_000)
        world.runClean(THREADS)
        assertEquals(2, world.sends(id).size)
    }
}
