package dev.terncode.testing.outbox

import dev.terncode.testing.outbox.Fate.AnswerLost
import dev.terncode.testing.outbox.Fate.Hangs
import dev.terncode.testing.outbox.Fate.NeverArrives
import dev.terncode.testing.outbox.Fate.ThrowsArrived
import dev.terncode.testing.outbox.Fate.ThrowsSocketStays
import dev.terncode.testing.outbox.Fate.ThrowsUnsent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Decision 008.2, 008.3, 008.7 and 008.8: a transport, a store and a listener that fail, and replies that are late. */
abstract class OutboxErrorSuite(private val factory: OutboxFactory) {
    private fun world(vararg fates: Fate) = OutboxWorld(factory, strict = true).also { it.fates += fates }

    private val storeIsFull: (Int) -> Boolean = { true }
    private val storeIsWell: (Int) -> Boolean = { false }

    // The transport

    @Test
    fun `a transport that throws after the row is stored leaves the command uncertain`() {
        for ((fate, sends) in mapOf(ThrowsUnsent to 2, ThrowsArrived to 1)) {
            val world = world(fate).apply { online() }
            val id = world.send("hello")
            assertEquals(Status.Unknown, world.outbox.status(id), "$fate")
            world.runClean(THREADS)
            assertEquals(sends, world.sends(id).size, "$fate")
            assertEquals(1, world.server.runs.size, "$fate")
        }
    }

    @Test
    fun `a transport that throws on a socket that seems to live on leads to a look-up all the same`() {
        val world = world(ThrowsSocketStays).apply { online() }
        val id = world.send("hello")
        assertEquals(Status.Unknown, world.outbox.status(id))
        world.runClean(THREADS)
        assertEquals(1, world.server.runs.size, "nothing stays stuck")
    }

    @Test
    fun `a transport that throws does not keep other threads waiting`() {
        val world = world(ThrowsSocketStays)
        world.send("one", A)
        world.send("two", B)
        world.online()
        assertTrue(world.server.runs.any { "two" in it.payload }, "${world.server.runs}")
        world.runClean(THREADS)
        assertEquals(2, world.server.runs.size)
    }

    @Test
    fun `three sends that throw are three sends`() {
        val world = world(ThrowsUnsent, ThrowsUnsent, ThrowsUnsent).apply { online() }
        val id = world.send("hello")
        repeat(10) { world.online(); world.advance(2_000) }
        world.waitForTheEnd()
        assertEquals(3, world.sends(id).size)
        assertEquals(Status.NotDelivered, world.outbox.status(id))
    }

    // The store

    @Test
    fun `a submit that cannot be stored throws, and nothing has happened`() {
        val world = world().apply { online() }
        world.disk.fails = storeIsFull
        assertNull(world.submit(SendMessage(A, "hello")))
        assertEquals(1, world.refusals)
        assertTrue(world.outbox.commands().isEmpty() && world.sent.isEmpty())
        world.disk.fails = storeIsWell
        val id = world.send("hello")
        world.runClean(THREADS)
        assertEquals(listOf(id), world.server.runs.map { it.commandId })
    }

    @Test
    fun `a submit that cannot be stored overtakes nothing, at whichever write it fails`() {
        for (at in 0..3) {
            val world = world(NeverArrives).apply { online() }
            val first = world.send("first")
            val calls = world.disk.calls
            world.disk.fails = { it == calls + at }
            val second = world.submit(SendMessage(A, "second"))
            world.runClean(THREADS)
            assertEquals(if (second == null) 2 else 1, world.sends(first).size, "write $at failed, the second is $second")
        }
    }

    @Test
    fun `when the row is stored, submit returns although everything after it fails`() {
        val world = world().apply { online() }
        val calls = world.disk.calls
        world.disk.fails = { it > calls }
        val id = world.send("hello")
        assertTrue(world.sent.isEmpty(), "the write before the send failed, so it was not sent")
        assertEquals(Status.Queued, world.outbox.status(id))
        world.offline(5)
        assertTrue(world.sent.isEmpty())
        world.runClean(THREADS)
        assertEquals(1, world.sends(id).size)
    }

    @Test
    fun `a failed write before a repeat means not sent, and does not count as a send`() {
        val world = world(NeverArrives).apply { online() }
        val id = world.send("hello")
        world.disk.fails = storeIsFull
        repeat(5) { world.online(); world.advance(1_000) }
        assertEquals(1, world.sends(id).size)
        world.disk.fails = storeIsWell
        world.advance(1_000)
        world.runClean(THREADS)
        assertEquals(2, world.sends(id).size)
    }

    @Test
    fun `a store that fails during a disconnect`() {
        val world = world(Hangs, Hangs).apply { online() }
        val one = world.send("one", A)
        val two = world.send("two", B)
        world.server.handle(world.sends(two).single().command)
        world.disk.fails = storeIsFull
        world.disconnect()
        assertEquals(listOf(Status.Unknown, Status.Unknown), listOf(one, two).map(world.outbox::status))
        world.online()
        world.disk.fails = storeIsWell
        world.runClean(THREADS)
        assertEquals(listOf(2, 1), listOf(one, two).map { world.sends(it).size })
        assertEquals(2, world.server.runs.size)
    }

    @Test
    fun `a disconnect that could not be stored and a restart`() {
        val world = world(Hangs).apply { online() }
        val id = world.send("one")
        world.disk.fails = storeIsFull
        world.disconnect()
        world.crash()
        world.disk.fails = storeIsWell
        assertEquals(Status.Unknown, world.outbox.status(id))
        world.runClean(THREADS)
        assertEquals(2, world.sends(id).size)
    }

    @Test
    fun `a reply, an effect and a refusal that cannot be stored are not lost while the process lives`() {
        val world = world().apply { online() }
        world.server.refuse += "bad"
        val good = world.send("good", A)
        val bad = world.send("bad", B)
        world.disk.fails = storeIsFull
        world.answer()
        world.stream()
        world.disk.fails = storeIsWell
        world.runClean(THREADS)
        assertEquals(listOf(1, 1), listOf(good, bad).map { world.sends(it).size })
        assertEquals(Status.Rejected, world.outbox.status(bad))
    }

    @Test
    fun `discard and retry that cannot be stored change nothing`() {
        val world = world(NeverArrives).apply { online() }
        val id = world.send("hello")
        world.offline(130)
        world.online()
        world.settled()
        assertEquals(Status.NotDelivered, world.outbox.status(id))
        world.disk.fails = storeIsFull
        assertEquals(false, world.discard(id))
        world.retry(id)
        assertEquals(2, world.refusals)
        assertEquals(Status.NotDelivered, world.outbox.status(id))
        world.runClean(THREADS)
        assertEquals(1, world.sends(id).size)
    }

    // The listener

    @Test
    fun `a listener that throws changes nothing`() {
        val world = world(AnswerLost, ThrowsUnsent)
        world.server.pending[B] = mutableSetOf("request-1")
        world.listenerThrows = true
        world.online()
        val ids = listOf(world.send("one"), world.submit(AnswerRequest(B, "request-1", "accept")), world.send("two"))
        world.online()
        world.answer()
        world.stream()
        world.advance(1_000)
        assertEquals(3, ids.filterNotNull().size)
        world.runClean(THREADS)
        assertEquals(3, world.server.runs.size)
    }

    // Replies

    @Test
    fun `overdue is measured from the last send`() {
        val world = world(NeverArrives, Hangs).apply { online() }
        val id = world.send("hello")
        world.offline(40)
        world.online()
        assertEquals(2, world.sends(id).size, "sent again 40 s after the first time")
        world.advance(1_000)
        assertEquals(0, world.overdue.size, "41 s after the first send, 1 s after the last")
        world.offline(90)
        assertTrue(id in world.overdue, "a reply that does not come is noticed")
    }

    @Test
    fun `a reply that came is not overdue`() {
        val world = world().apply { online() }
        world.send("hello")
        world.answer()
        world.offline(300)
        assertEquals(0, world.overdue.size)
    }

    @Test
    fun `a late success is a receipt, so nothing goes again`() {
        val world = world(AnswerLost).apply { online() }
        val id = world.send("hello")
        world.connect()
        world.answerLate()
        assertEquals(Status.Acked, world.outbox.status(id))
        world.runClean(THREADS)
        assertEquals(1, world.sends(id).size)
    }

    @Test
    fun `a late success takes back not delivered`() {
        val world = world(Hangs).apply { online() }
        val id = world.send("hello")
        world.disconnect()
        world.offline(130)
        world.online()
        world.settled()
        assertEquals(Status.NotDelivered, world.outbox.status(id))
        world.reply(id, world.server.handle(world.sends(id).single().command))
        assertNotEquals(Status.NotDelivered, world.outbox.status(id))
        world.retry(id)
        world.runClean(THREADS)
        assertEquals(1, world.sends(id).size)
    }

    @Test
    fun `a late refusal is a refusal`() {
        val world = world(AnswerLost).apply { online() }
        world.server.refuse += "bad"
        val id = world.send("bad")
        world.connect()
        world.answerLate()
        assertEquals(Status.Rejected, world.outbox.status(id))
        world.runClean(THREADS)
        assertEquals(1, world.sends(id).size)
    }

    @Test
    fun `the reply of the first send may come while the second is under way, and then the second's`() {
        val world = world(Hangs, Hangs).apply { online() }
        val id = world.send("hello")
        world.disconnect()
        world.online()
        val command = world.sends(id).also { assertEquals(2, it.size) }.first().command
        repeat(2) { world.reply(id, world.server.handle(command)) }
        world.runClean(THREADS)
        assertEquals(1, world.server.runs.size)
    }

    @Test
    fun `a late reply to what was taken back or never known is nothing`() {
        val world = world(NeverArrives).apply { online() }
        val id = world.send("hello")
        world.offline(130)
        world.online()
        world.settled()
        assertTrue(world.discard(id))
        world.reply(id, Reply.Refused("too late"))
        world.reply("cmd-nobody", Reply.Accepted(7))
        assertTrue(world.outbox.commands().isEmpty())
        world.runClean(THREADS)
    }
}
