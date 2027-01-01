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

    private companion object {
        const val NEW = "thread-new"
    }
}
