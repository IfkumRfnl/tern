package dev.terncode.testing.outbox

import dev.terncode.testing.outbox.Fate.Hangs
import dev.terncode.testing.outbox.Fate.NeverArrives
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

/** Decision 008.6: an unreadable row is kept, shown, never retried, never confirmed, and cannot disturb its thread. */
abstract class OutboxDamagedRowSuite(private val factory: OutboxFactory) {
    private fun world(vararg fates: Fate) = OutboxWorld(factory, strict = true).also { it.fates += fates }

    private fun damaged(state: String, messageId: String? = "msg-old", payload: String = "old text") =
        StoredCommand(OutgoingCommand("cmd-old", A, messageId, payload), state)

    private fun started(vararg rows: StoredCommand) = world().apply {
        rows.forEach(disk::inject)
        crash()
    }

    private fun assertKept(world: OutboxWorld, row: StoredCommand, where: String) {
        val id = row.command.commandId
        assertEquals(Status.Unreadable, world.outbox.status(id), where)
        assertEquals(row, world.disk[id], "$where, the row")
        assertTrue(ShownCommand(id, Status.Unreadable, row.command.payload) in world.outbox.list(A), where)
        assertTrue(world.sends(id).isEmpty(), where)
    }

    @TestFactory
    fun `it is kept and shown, and nothing changes it`(): List<DynamicTest> = KINDS.map { (kind, state) ->
        DynamicTest.dynamicTest(kind) {
            val row = damaged(state)
            val world = started(row)
            assertKept(world, row, "after the start")
            world.offline(130)
            world.online()
            assertKept(world, row, "after a look-up")
            world.retry("cmd-old")
            assertKept(world, row, "after Retry")
            world.server.runs += row.command
            world.stream()
            assertKept(world, row, "with its message in the thread")
            world.disconnect()
            world.online()
            assertKept(world, row, "with its message in the look-up")
            world.advance(2 * OutboxWorld.DAY)
            world.crash()
            assertKept(world, row, "after another start, two days later")
        }
    }

    @TestFactory
    fun `it holds nothing up in its thread`(): List<DynamicTest> = KINDS.map { (kind, state) ->
        DynamicTest.dynamicTest(kind) {
            val row = damaged(state)
            val world = started(row)
            val first = world.send("first")
            world.fates += NeverArrives
            val second = world.send("second", B)
            world.online()
            world.runClean(THREADS)
            assertEquals(listOf(1, 2), listOf(first, second).map { world.sends(it).size }.sorted())
            assertEquals(setOf(first, second), world.server.runs.map { it.commandId }.toSet())
            assertKept(world, row, "at the end")
        }
    }

    @TestFactory
    fun `only the user removes it`(): List<DynamicTest> = KINDS.map { (kind, state) ->
        DynamicTest.dynamicTest(kind) {
            val world = started(damaged(state))
            world.online()
            world.delete(A)
            assertKept(world, damaged(state), "in a deleted thread")
            assertTrue(world.discard("cmd-old"))
            assertNull(world.outbox.status("cmd-old"))
            assertNull(world.disk["cmd-old"])
            assertTrue(world.outbox.list(A).isEmpty())
        }
    }

    @Test
    fun `an answer is not called answered elsewhere, and several rows do not disturb each other`() {
        val answer = damaged("garbage", messageId = null, payload = "request-1 accept")
        val other = StoredCommand(OutgoingCommand("cmd-older", A, null, ""), "{")
        val world = started(answer, other)
        world.online()
        world.runClean(THREADS)
        assertKept(world, answer, "the request does not wait")
        assertKept(world, other, "an empty payload")
        assertEquals(listOf("cmd-old", "cmd-older"), world.outbox.list(A).map { it.commandId })
    }

    @Test
    fun `it stands where it was stored, between readable ones`() {
        val world = world()
        val first = world.send("first")
        world.disk.inject(damaged("garbage"))
        val last = world.send("last")
        world.crash()
        assertEquals(listOf(first, "cmd-old", last), world.outbox.list(A).map { it.commandId })
        assertEquals(listOf(Status.Queued, Status.Unreadable, Status.Queued), world.outbox.list(A).map { it.status })
        world.runClean(THREADS)
        assertEquals(listOf(first, last), world.server.runs.map { it.commandId })
    }

    /** A row of every status, damaged in ways that may or may not be readable: no harm is all that is asked. */
    @TestFactory
    fun `a row that was cut or changed does no harm`(): List<DynamicTest> = real().flatMap { row ->
        mutations(row.state).map { state ->
            DynamicTest.dynamicTest("\"${row.state.take(40)}\" as \"${state.take(60)}\"") {
                val world = OutboxWorld(factory)
                world.disk.inject(row.copy(state = state))
                world.crash()
                val id = row.command.commandId
                assertTrue(world.outbox.status(id) != null, "it was dropped")
                val next = "${world.submit(SendMessage(A, "next"))}"
                val other = "${world.submit(SendMessage(B, "other"))}"
                repeat(5) { world.connect(); THREADS.filter { it !in world.shown }.forEach(world::synchronize); world.answer(); world.stream(); world.advance(70_000) }
                assertEquals(1, world.sends(other).size)
                assertEquals(1, world.sends(next).size)
                assertTrue(world.sends(id).size <= OutboxWorld.MAX_SENDS)
                assertFalse(world.outbox.status(id) == Status.Confirmed && world.server.runs.none { it.commandId == id })
            }
        }
    }

    /** What the outbox itself writes for a command that is queued, in flight, uncertain and rejected. */
    private fun real(): List<StoredCommand> {
        val world = world(Hangs)
        val id = world.send("old text")
        val rows = arrayListOf(world.disk[id])
        world.online()
        rows += world.disk[id]
        world.disconnect()
        rows += world.disk[id]
        val refusing = world().apply { server.refuse += "old" }
        refusing.online()
        val refused = refusing.send("old text")
        refusing.answer()
        rows += refusing.disk[refused]
        return rows.filterNotNull().distinct().map { StoredCommand(it.command.copy(commandId = "cmd-old", messageId = "msg-old"), it.state) }
    }

    private fun mutations(state: String): List<String> {
        val cuts = (0 until state.length step maxOf(1, state.length / 8)).map { state.take(it) }
        val changed = state.indices.step(maxOf(1, state.length / 12)).map { state.replaceRange(it, it + 1, "\u0007") }
        val numbers = listOf("-1", "99999999999999999999", "1e999", "9223372036854775807", "").map { state.replace(Regex("\\d+"), it) }
        return (cuts + changed + numbers + state.reversed() + (state + state) + state.lowercase() + state.uppercase()).distinct() - state
    }

    private companion object {
        val KINDS = mapOf(
            "empty" to "", "blank" to "  \n", "a word" to "garbage", "an open brace" to "{", "an empty object" to "{}", "an empty list" to "[]", "null" to "null",
            "a number" to "1e999", "a NUL" to "\u0000", "half a character" to "\uD800", "another version" to "v999|Teleported|{\"sends\":1}",
            "very long" to "x".repeat(200_000), "deeply nested" to "[".repeat(50_000),
        )
    }
}
