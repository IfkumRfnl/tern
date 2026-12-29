package dev.terncode.testing.outbox

import dev.terncode.testing.outbox.Fate.Hangs
import dev.terncode.testing.outbox.Fate.RefusedEarly
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** T-0104e 3: a command that was rejected can always be got rid of. What older pages have to do with it: EnvironmentExitTest in core/sync. */
abstract class OutboxExitSuite(private val factory: OutboxFactory) {
    private fun world(vararg fates: Fate) = OutboxWorld(factory, strict = true, third = true).also {
        it.fates += fates
        it.server.refuse += "bad"
        it.server.others(A, 60, from = it.serverNow - 7_200_000, step = 60_000)
        it.server.window[A] = 10
    }

    private fun OutboxWorld.status(id: String) = outbox.status(id)

    /** Refused, and the answer was lost; asked again: T3 has a receipt that it was rejected. */
    private fun previouslyRejected(): Pair<OutboxWorld, String> {
        val world = world(Hangs).apply { online() }
        val id = world.send("bad")
        world.server.handle(world.sends(id).single().command)
        world.disconnect()
        world.online()
        assertEquals(2, world.sends(id).size)
        world.answer()
        assertEquals(Status.Rejected, world.status(id))
        return world to id
    }

    @Test
    fun `what was rejected before needs no look-up`() {
        val (world, id) = previouslyRejected()
        assertTrue(world.discard(id), "there is a receipt that says that nothing was done")
        assertNull(world.status(id))
        world.runClean(THREADS)
        assertTrue(world.server.runs.isEmpty())
    }

    @Test
    fun `nor offline, nor after a restart, nor when nothing can be proven`() {
        for (how in 0..2) {
            val (world, id) = previouslyRejected()
            world.server.others(A, 500, from = world.serverNow + 100)
            if (how == 0) world.disconnect() else world.crash()
            if (how == 2) world.online()
            assertEquals(Status.Rejected, world.status(id))
            assertTrue(world.discard(id), "$how")
        }
    }

    @Test
    fun `any other rejection does`() {
        for (restart in listOf(false, true)) {
            val world = world(RefusedEarly).apply { online() }
            val id = world.send("hello")
            world.answer()
            if (restart) world.crash()
            assertEquals(Status.Rejected, world.status(id))
            assertFalse(world.discard(id), "restart $restart")
        }
    }

    /** Nothing can show any more whether this answer or another one ended the request. */
    @Test
    fun `a rejected answer whose request waits no longer is answered`() {
        for (restart in listOf(false, true)) {
            val world = world(RefusedEarly)
            world.server.pending[B] = mutableSetOf("request-1")
            world.online()
            val id = requireNotNull(world.submit(AnswerRequest(B, "request-1", "accept")))
            world.answer()
            assertEquals(Status.Rejected, world.status(id))
            assertFalse(world.discard(id))
            world.server.answerElsewhere(B, "request-1")
            if (restart) world.crash() else world.disconnect()
            world.online()
            assertEquals(Status.AnsweredElsewhere, world.status(id), "restart $restart")
            assertTrue(world.discard(id))
        }
    }

    @Test
    fun `a rejected answer whose request still waits can be taken back`() {
        val world = world(RefusedEarly)
        world.server.pending[B] = mutableSetOf("request-1")
        world.online()
        val id = requireNotNull(world.submit(AnswerRequest(B, "request-1", "accept")))
        world.answer()
        world.disconnect()
        world.online()
        assertEquals(Status.Rejected, world.status(id))
        assertTrue(world.discard(id))
    }

    @Test
    fun `a rejected Stop, and a rejected thread`() {
        val world = world(RefusedEarly, RefusedEarly).apply { online() }
        val stop = requireNotNull(world.stop(StopRun(A, "run-1")))
        val new = requireNotNull(world.create(CreateThread("thread-new", "bad")))
        world.answer()
        assertEquals(listOf(Status.Rejected, Status.Rejected), listOf(stop, new).map { world.status(it) })
        world.disconnect()
        world.online()
        world.synchronize("thread-new")
        assertTrue(world.discard(stop))
        assertTrue(world.discard(new))
    }
}
