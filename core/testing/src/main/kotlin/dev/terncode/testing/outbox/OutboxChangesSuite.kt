package dev.terncode.testing.outbox

import dev.terncode.testing.outbox.Fate.AnswerLost
import dev.terncode.testing.outbox.Fate.NeverArrives
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Decision 008.13: per-command changes and an immutable list per thread. That every change is told, after it happened and
 * under the right thread, is checked by [Invariants] in every strict world.
 */
abstract class OutboxChangesSuite(private val factory: OutboxFactory) {
    private fun world(vararg fates: Fate) = OutboxWorld(factory, strict = true).also { it.fates += fates }

    @Test
    fun `every step of a message is told`() {
        val world = world().apply { online() }
        val seen = ArrayList<Status?>()
        world.onChange = { seen += world.outbox.status(it) }
        world.send("hello")
        world.answer()
        world.stream()
        val steps = seen.fold(ArrayList<Status?>()) { all, next -> all.also { if (it.lastOrNull() != next || it.isEmpty()) it += next } }
        assertEquals(listOf(Status.InFlight, Status.Acked), steps.filter { it == Status.InFlight || it == Status.Acked })
        assertTrue(steps.last() == null || steps.last() == Status.Confirmed, "$steps")
    }

    @Test
    fun `a change of one command is not told as a change of others`() {
        val world = world(NeverArrives).apply { online() }
        val lost = world.send("lost", A)
        world.offline(130)
        world.online()
        world.settled()
        assertEquals(Status.NotDelivered, world.outbox.status(lost))
        world.told.clear()
        val other = world.send("other", B)
        world.answer()
        world.stream()
        assertEquals(setOf(other), world.told.toSet())
    }

    @Test
    fun `nothing is told when nothing changes`() {
        val world = world(NeverArrives).apply { online() }
        world.send("lost", A)
        world.offline(130)
        world.online()
        world.settled()
        world.told.clear()
        world.offline(50)
        repeat(3) { world.synchronize(A) }
        assertEquals(emptyList<String>(), world.told)
    }

    @Test
    fun `the list of a thread has its commands in order, with what they are`() {
        val world = world(AnswerLost).apply { online() }
        world.server.pending[B] = mutableSetOf("request-1")
        val first = world.send("one")
        val elsewhere = world.submit(AnswerRequest(B, "request-1", "accept"))
        val second = world.send("two")
        assertEquals(listOf(first to Status.Unknown, second to Status.Queued), world.outbox.list(A).map { it.commandId to it.status })
        assertEquals(listOf(elsewhere to Status.Queued), world.outbox.list(B).map { it.commandId to it.status })
        assertTrue(world.outbox.list(C).isEmpty())
        assertTrue("one" in world.outbox.list(A).first().payload)
        world.crash()
        assertEquals(listOf(first, second), world.outbox.list(A).map { it.commandId })
    }

    @Test
    fun `a list that was handed out never changes`() {
        val world = world(NeverArrives).apply { online() }
        val handed = ArrayList<Pair<List<ShownCommand>, List<ShownCommand>>>()
        val take = { handed += world.outbox.list(A).let { it to it.map { line -> line.copy() } } }
        take()
        world.onChange = { take() }
        val id = world.send("one")
        world.send("two")
        world.online()
        world.answer()
        world.stream()
        world.discard(id)
        world.runClean(THREADS)
        assertTrue(handed.size > 4)
        for ((list, copy) in handed) assertEquals(copy, list)
    }

    @Test
    fun `a listener may ask while it is told`() {
        val world = world(NeverArrives)
        world.server.pending[B] = mutableSetOf("request-1")
        world.onChange = { id ->
            val status = world.outbox.status(id)
            val lines = (THREADS + C).flatMap { world.outbox.list(it) }
            assertEquals(status, lines.firstOrNull { it.commandId == id }?.status, "the list and the status of $id")
            assertEquals(world.outbox.commands().toSet(), lines.map { it.commandId }.toSet())
        }
        world.send("one")
        world.submit(AnswerRequest(B, "request-1", "accept"))
        world.online()
        world.send("two")
        world.online()
        world.runClean(THREADS)
        assertEquals(3, world.sent.map { it.command.commandId }.toSet().size)
    }
}
