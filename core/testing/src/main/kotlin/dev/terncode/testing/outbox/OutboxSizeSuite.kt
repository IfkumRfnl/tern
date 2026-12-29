package dev.terncode.testing.outbox

import dev.terncode.testing.outbox.Fate.Hangs
import dev.terncode.testing.outbox.Fate.NeverArrives
import dev.terncode.testing.outbox.Fate.RefusedEarly
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

/**
 * Decision 011.4. Android reads rows through a cursor window of 2 MB: one row that does not fit fails the query, and
 * with it every row of a query that reads them together. What a file does with such rows is in `OutboxRowsSuite`.
 */
abstract class OutboxSizeSuite(private val factory: OutboxFactory) {
    private fun world(vararg fates: Fate) = OutboxWorld(factory, strict = true, third = true).also { it.fates += fates }

    private fun assertRefused(world: OutboxWorld, wanted: Intent) {
        val calls = world.disk.calls
        val before = world.outbox.commands()
        world.told.clear()
        assertNull(world.submit(wanted))
        assertEquals(1, world.refusals)
        assertEquals(before, world.outbox.commands())
        assertEquals(calls, world.disk.calls, "nothing is written")
        assertTrue(world.told.isEmpty(), "nothing is told")
    }

    @Test
    fun `a command above 200,000 characters is refused at submit, and nothing has happened`() {
        for (text in listOf("x".repeat(LIMIT + 1), "é".repeat(LIMIT + 1), "y".repeat(3_000_000))) {
            val world = world().apply { online() }
            assertRefused(world, SendMessage(A, text))
            assertRefused(world().apply { online() }, AnswerRequest(A, "request-1", text))
            val id = world.send("short")
            world.runClean(THREADS)
            assertEquals(listOf(id), world.server.runs.map { it.commandId })
        }
    }

    @Test
    fun `up to 200,000 it is taken, kept and sent`() {
        for (text in listOf("x".repeat(LIMIT), "é".repeat(LIMIT), "z".repeat(120_001))) {
            val world = world()
            val id = world.send(text)
            world.crash()
            assertEquals(Status.Queued, world.outbox.status(id))
            world.runClean(THREADS)
            assertEquals(text, world.server.runs.single().payload)
        }
    }

    @Test
    fun `one that is refused at submit overtakes nothing and replaces nothing`() {
        val world = world(NeverArrives).apply { online() }
        val first = world.send("first")
        assertRefused(world, SendMessage(A, "x".repeat(LIMIT + 1)))
        world.runClean(THREADS)
        assertEquals(2, world.sends(first).size, "nothing else was sent in the thread, so it is sent again")
    }

    @Test
    fun `the text of a refusal is cut`() {
        val text = "No. " + "Because. ".repeat(200_000)
        for (restart in listOf(false, true)) {
            val world = world(Hangs).apply { online() }
            val id = world.send("hello")
            world.reply(id, Reply.Refused(text, Refusal.BeforeAnything))
            if (restart) world.crash()
            assertEquals(Status.Rejected, world.outbox.status(id))
            val kept = checkNotNull(world.outbox.refusal(id))
            assertTrue(kept.length <= REFUSAL, "${kept.length} characters")
            assertEquals(text.take(REFUSAL - 100), kept.take(REFUSAL - 100))
            assertTrue(checkNotNull(world.disk[id]).state.length < 5 * REFUSAL, "the state is ${world.disk[id]?.state?.length} characters")
        }
    }

    @Test
    fun `a short refusal is kept as it is`() {
        val world = world(RefusedEarly).apply { online() }
        val id = world.send("hello")
        assertNull(world.outbox.refusal(id))
        world.answer()
        world.crash()
        assertEquals("Provider instance \"fake\" is disabled.", world.outbox.refusal(id))
        assertNull(world.outbox.refusal("cmd-nobody"))
    }

    // Rows that cannot be read

    /** Three messages that wait; the one at [at] cannot be read at the next start. */
    private fun unreadable(at: Int): Triple<OutboxWorld, List<String>, String> {
        val world = world()
        val ids = listOf("one", "two", "three").map { world.send(it) }
        world.disk.unreadable += ids[at]
        world.crash()
        return Triple(world, ids, ids[at])
    }

    @TestFactory
    fun `a row that cannot be read takes nothing else with it`(): List<DynamicTest> = (0..2).map { at ->
        DynamicTest.dynamicTest("row $at") {
            val (world, ids, bad) = unreadable(at)
            assertEquals(ids, world.outbox.commands(), "it stands where it was stored")
            assertEquals(ids.map { if (it == bad) Status.Unreadable else Status.Queued }, ids.map(world.outbox::status))
            assertEquals(ids, world.outbox.list(A).map { it.commandId })
            assertEquals(Status.Unreadable, world.outbox.list(A)[at].status)
            world.runClean(THREADS)
            assertEquals(ids - bad, world.server.runs.map { it.commandId })
            assertEquals(Status.Unreadable, world.outbox.status(bad))
            assertNotNull(world.disk[bad], "it is kept")
        }
    }

    @Test
    fun `all rows that cannot be read`() {
        val world = world()
        val ids = listOf("one", "two").map { world.send(it) }
        val other = world.send("three", B)
        world.disk.unreadable += ids + other
        world.crash()
        assertEquals(List(3) { Status.Unreadable }, (ids + other).map(world.outbox::status))
        assertEquals(listOf(other), world.outbox.list(B).map { it.commandId })
        val next = world.send("next")
        world.runClean(THREADS)
        assertEquals(listOf(next), world.server.runs.map { it.commandId })
    }

    @Test
    fun `it is not touched, not retried, not sent again, and only the user removes it`() {
        val (world, _, bad) = unreadable(1)
        val row = world.disk[bad]
        world.online()
        world.retry(bad)
        world.sendAgain(bad)
        world.offline(130)
        assertEquals(Status.Unreadable, world.outbox.status(bad))
        assertEquals(row, world.disk[bad])
        assertTrue(world.sends(bad).isEmpty())
        assertTrue(world.discard(bad))
        assertNull(world.outbox.status(bad))
        assertNull(world.disk[bad])
        world.crash()
        assertNull(world.outbox.status(bad))
    }

    @Test
    fun `a row that can be read again at a later start is what it was`() {
        val (world, ids, bad) = unreadable(0)
        world.runClean(THREADS)
        world.disk.unreadable.clear()
        world.crash()
        assertEquals(Status.Queued, world.outbox.status(bad))
        world.runClean(THREADS)
        assertEquals(ids.toSet(), world.server.runs.map { it.commandId }.toSet())
    }

    @TestFactory
    fun `whatever state it was in`(): List<DynamicTest> = STATES.map { (name, reach) ->
        DynamicTest.dynamicTest(name) {
            val world = world()
            val id = reach(world)
            world.disk.unreadable += id
            world.crash()
            assertEquals(Status.Unreadable, world.outbox.status(id))
            val next = world.send("next")
            world.runClean(THREADS)
            assertEquals(1, world.sends(next).size)
            assertEquals(Status.Unreadable, world.outbox.status(id))
            assertNotNull(world.disk[id])
        }
    }

    private companion object {
        const val LIMIT = 200_000
        const val REFUSAL = 2_000

        val STATES: Map<String, (OutboxWorld) -> String> = mapOf(
            "in flight" to { world -> world.fates += Hangs; world.online(); world.send("hello") },
            "unknown" to { world -> world.fates += NeverArrives; world.online(); world.send("hello") },
            "acknowledged" to { world -> world.online(); world.send("hello").also { world.answer() } },
            "rejected" to { world -> world.fates += RefusedEarly; world.online(); world.send("hello").also { world.answer() } },
            "not delivered" to { world -> world.fates += NeverArrives; world.online(); world.send("hello").also { world.offline(130); world.online() } },
        )
    }
}
