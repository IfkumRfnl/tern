package dev.terncode.testing.outbox

import dev.terncode.testing.outbox.Fate.AnswerLost
import dev.terncode.testing.outbox.Fate.AppliedThenRefused
import dev.terncode.testing.outbox.Fate.Hangs
import dev.terncode.testing.outbox.Fate.NeverArrives
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Decision 011.7: a created thread proves its create command. Thread ids are the client's (`Orchestrator.ts` `dispatchThreadCreate`). */
abstract class OutboxCreateSuite(private val factory: OutboxFactory) {
    private fun world(vararg fates: Fate) = OutboxWorld(factory, strict = true, third = true).also { it.fates += fates }

    private val all = THREADS + NEW

    private fun OutboxWorld.create(): String = requireNotNull(create(CreateThread(NEW, "A new thread")))

    private fun OutboxWorld.onlineAll() { connect(); all.forEach { synchronize(it) } }

    private fun OutboxWorld.status(id: String) = outbox.status(id)

    private fun assertConfirmed(world: OutboxWorld, id: String) = assertTrue(world.status(id).let { it == null || it == Status.Confirmed }, "${world.status(id)}")

    @Test
    fun `a thread that is there proves its create command`() {
        for (restart in listOf(false, true)) {
            val world = world(AnswerLost).apply { onlineAll() }
            val id = world.create()
            assertEquals(Status.Unknown, world.status(id))
            if (restart) world.crash()
            world.onlineAll()
            assertConfirmed(world, id)
            world.runClean(all)
            assertEquals(1, world.sends(id).size)
        }
    }

    @Test
    fun `also after two minutes, and after a refusal that says nothing`() {
        val late = world(AnswerLost).apply { onlineAll() }
        val lost = late.create()
        late.offline(130)
        assertEquals(Status.Unknown, late.status(lost))
        late.onlineAll()
        assertConfirmed(late, lost)

        val refused = world(AppliedThenRefused).apply { onlineAll() }
        val id = refused.create()
        refused.answer()
        refused.disconnect()
        refused.onlineAll()
        assertConfirmed(refused, id)
    }

    @Test
    fun `an acknowledged one is confirmed when the thread is seen`() {
        val world = world().apply { onlineAll() }
        val id = world.create()
        world.answer()
        world.synchronize(NEW)
        assertConfirmed(world, id)
    }

    @Test
    fun `a thread that is not there does not prove it, and it comes to an end`() {
        val world = world(NeverArrives).apply { onlineAll() }
        val id = world.create()
        world.onlineAll()
        assertTrue(world.status(id) in setOf(Status.Unknown, Status.InFlight), "${world.status(id)}")
        world.runClean(all)
        if (world.server.runs.isEmpty()) assertEquals(Status.NotDelivered, world.status(id)) else assertConfirmed(world, id)
        assertEquals(1, world.sends(id).map { it.command }.toSet().size)
    }

    @Test
    fun `another thread proves nothing`() {
        val world = world(NeverArrives).apply { onlineAll() }
        val id = world.create()
        world.offline(130)
        world.connect()
        THREADS.forEach { world.synchronize(it) }
        assertEquals(Status.Unknown, world.status(id))
    }

    @Test
    fun `the first message waits for its thread`() {
        for (fate in listOf(Fate.Answered, AnswerLost, NeverArrives, Hangs)) {
            val world = world(fate)
            val id = world.create()
            val first = world.send("first", NEW)
            world.connect()
            assertEquals(0, world.sends(first).size, "$fate")
            world.disconnect()
            world.runClean(all)
            if (world.server.runs.isEmpty()) continue
            assertConfirmed(world, id)
            assertEquals(listOf(id, first), world.server.runs.map { it.commandId }, "$fate")
        }
    }

    @Test
    fun `a thread that is there proves nothing about the messages in it`() {
        val world = world(Fate.Answered, NeverArrives)
        val id = world.create()
        val first = world.send("first", NEW)
        world.connect()
        world.answer()
        world.synchronize(NEW)
        world.disconnect()
        world.offline(130)
        world.onlineAll()
        assertConfirmed(world, id)
        world.settled()
        assertEquals(Status.NotDelivered, world.status(first))
    }

    private companion object {
        const val NEW = "thread-new"
    }
}
