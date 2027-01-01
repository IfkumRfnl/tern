package dev.terncode.testing.outbox

import dev.terncode.testing.outbox.Fate.AnswerLost
import dev.terncode.testing.outbox.Fate.Hangs
import dev.terncode.testing.outbox.Fate.NeverArrives
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * PLAN.md 4.3 "Uncertain mutations" and what S1 measured about duplicate commands. The rules of every send are in
 * [OutboxWorld.send]; the tests below bring the outbox into each situation and check where it ends.
 */
abstract class OutboxRulesSuite(private val factory: OutboxFactory) {
    private fun world(vararg fates: Fate) = OutboxWorld(factory).also { it.fates += fates }

    private fun OutboxWorld.online() { connect(); THREADS.forEach(::synchronize) }

    private fun OutboxWorld.send(text: String, thread: String = A): String = requireNotNull(submit(SendMessage(thread, text)))

    /** An answer: unlike a message it is looked up before it goes again, three times and for two minutes at most. */
    private fun OutboxWorld.accept(): String {
        server.pending[A] = mutableSetOf("request-1")
        online()
        return requireNotNull(submit(AnswerRequest(A, "request-1", "accept")))
    }

    private fun OutboxWorld.reconnect() { disconnect(); advance(500); online() }

    @Test
    fun `a message is sent once, acknowledged, then confirmed by the stream`() {
        val world = world().apply { online() }
        val id = world.send("hello")
        assertEquals(Status.InFlight, world.outbox.status(id))
        world.answer()
        assertEquals(Status.Acked, world.outbox.status(id), "success says only that the command id has a receipt")
        world.stream()
        assertTrue(world.outbox.status(id).let { it == null || it == Status.Confirmed })
        world.runClean(THREADS)
        assertEquals(1, world.sends(id).size)
    }

    @Test
    fun `the event may arrive before the reply`() {
        val world = world().apply { online() }
        val id = world.send("hello")
        world.stream()
        world.answer()
        world.runClean(THREADS)
        assertEquals(1, world.sends(id).size)
    }

    @Test
    fun `an effect seen in the stream confirms although the reply is lost`() {
        val world = world(Hangs).apply { online() }
        val id = world.send("hello")
        world.server.handle(world.sends(id).single().command)
        world.stream()
        world.reconnect()
        world.runClean(THREADS)
        assertEquals(1, world.sends(id).size)
        assertEquals(1, world.server.runs.size)
    }

    @Test
    fun `an answer to a request is confirmed when the request is no longer pending`() {
        val world = world(AnswerLost)
        world.server.pending[A] = mutableSetOf("request-1", "request-2")
        world.online()
        val id = requireNotNull(world.submit(AnswerRequest(A, "request-1", "accept")))
        world.online()
        world.runClean(THREADS)
        assertEquals(1, world.sends(id).size)
        assertEquals(setOf("request-2"), world.server.facts(A).pendingRequestIds)
    }

    @Test
    fun `an answer to a request that did not arrive is sent again`() {
        val world = world(NeverArrives)
        world.server.pending[A] = mutableSetOf("request-1")
        world.online()
        val id = requireNotNull(world.submit(AnswerRequest(A, "request-1", "decline")))
        world.runClean(THREADS)
        assertEquals(2, world.sends(id).size)
        assertTrue(world.server.facts(A).pendingRequestIds.isEmpty())
    }

    @Test
    fun `offline messages wait and go out in order`() {
        val world = world()
        val ids = listOf("one", "two", "three").map { world.send(it) }
        assertTrue(world.sent.isEmpty())
        world.runClean(THREADS)
        assertEquals(ids, world.sent.map { it.command.commandId })
    }

    @Test
    fun `one command is in flight per thread, other threads do not wait`() {
        val world = world(Hangs, Hangs).apply { online() }
        world.send("one", A)
        world.send("two", A)
        val other = world.send("three", B)
        assertEquals(2, world.sent.size)
        assertEquals(other, world.sent.last().command.commandId)
        world.reconnect()
        world.runClean(THREADS)
        assertEquals(listOf("one", "two"), world.server.runs.filter { it.threadId == A }.map { run -> listOf("one", "two").first { it in run.payload } })
    }

    @Test
    fun `the socket dies before the command arrives, so the identical command goes again`() {
        val world = world(NeverArrives).apply { online() }
        val id = world.send("hello")
        assertEquals(Status.Unknown, world.outbox.status(id))
        world.runClean(THREADS)
        assertEquals(2, world.sends(id).size)
        assertEquals(1, world.sends(id).map { it.command }.toSet().size)
        assertEquals(1, world.server.runs.size)
    }

    @Test
    fun `an answer does not go again before the thread is synchronized`() {
        val world = world(NeverArrives)
        val id = world.accept()
        world.connect()
        repeat(20) { world.advance(1_000) }
        assertEquals(1, world.sends(id).size)
        world.synchronize(B)
        world.advance(1_000)
        assertEquals(1, world.sends(id).size, "another thread says nothing about this one")
        world.synchronize(A)
        world.runClean(THREADS)
        assertEquals(2, world.sends(id).size)
    }

    @Test
    fun `the reply was lost but the message is there, so it goes again and runs once`() {
        val world = world(AnswerLost).apply { online() }
        val id = world.send("hello")
        world.runClean(THREADS)
        assertEquals(1, world.sends(id).map { it.command }.toSet().size)
        assertEquals(1, world.server.runs.size)
    }

    @Test
    fun `a message that landed late is applied once although it was sent twice`() {
        val world = world(Hangs).apply { online() }
        val id = world.send("hello")
        val first = world.sends(id).single().command
        world.reconnect()
        world.server.handle(first)
        world.runClean(THREADS)
        assertEquals(1, world.server.runs.size)
        assertEquals(2, world.sends(id).size)
    }

    @Test
    fun `an answer is sent three times at most, then it is not delivered`() {
        val world = world(NeverArrives, NeverArrives, NeverArrives, NeverArrives, NeverArrives)
        val id = world.accept()
        repeat(10) { world.online(); world.advance(2_000) }
        assertEquals(OutboxWorld.MAX_SENDS, world.sends(id).size)
        world.waitForTheEnd()
        assertEquals(Status.NotDelivered, world.outbox.status(id))
        world.runClean(THREADS)
        assertEquals(OutboxWorld.MAX_SENDS, world.sends(id).size)
    }

    @Test
    fun `after two minutes an answer does not go again`() {
        val world = world(NeverArrives)
        val id = world.accept()
        world.advance(OutboxWorld.WINDOW + 1)
        world.online()
        world.settled()
        assertEquals(1, world.sends(id).size)
        assertEquals(Status.NotDelivered, world.outbox.status(id))
    }

    @Test
    fun `just before two minutes it still goes again`() {
        val world = world(NeverArrives)
        val id = world.accept()
        world.advance(OutboxWorld.WINDOW - 2_000)
        world.online()
        world.advance(1_000)
        assertEquals(2, world.sends(id).size)
    }

    @Test
    fun `two minutes end while the phone is offline`() {
        val world = world(NeverArrives)
        val id = world.accept()
        repeat(130) { world.advance(1_000) }
        // PLAN.md 4.3 says not delivered here; decision 008.1 corrects it to unknown until a look-up (LookUpSuite).
        assertTrue(world.outbox.status(id).let { it == Status.Unknown || it == Status.NotDelivered }, "the user must see it without a connection")
    }
}

/** Since 011.6 nothing is called not delivered within half a minute of its last send. */
/** T-0104e 2: half a minute after the first look-up of a connection, also when the last send is long ago. */
internal fun OutboxWorld.settled() = repeat(31) { advance(1_000) }

internal fun OutboxWorld.waitForTheEnd() = repeat(20) { advance(2_000) }

internal const val A = "thread-a"
internal const val B = "thread-b"
internal const val C = "thread-c"
internal val THREADS = listOf(A, B)
