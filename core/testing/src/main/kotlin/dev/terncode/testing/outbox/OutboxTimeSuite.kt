package dev.terncode.testing.outbox

import dev.terncode.testing.outbox.Fate.Hangs
import dev.terncode.testing.outbox.Fate.NeverArrives
import dev.terncode.testing.outbox.OutboxWorld.Companion.DAY
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Decision 011.6 (half a minute after the last send), 011.8 (when the store is tried again) and 011.13 (a clock that was set back). */
abstract class OutboxTimeSuite(private val factory: OutboxFactory) {
    private fun world(vararg fates: Fate) = OutboxWorld(factory, strict = true, third = true).also { it.fates += fates }

    private fun OutboxWorld.status(id: String) = outbox.status(id)

    // Half a minute

    /** Three sends within seconds, all lost, and a look-up right after the last. */
    private fun lostThreeTimes(): Pair<OutboxWorld, String> {
        val world = world(NeverArrives, NeverArrives, NeverArrives).apply { online() }
        val id = world.send("hello")
        repeat(2) { world.online(); world.advance(1_000) }
        assertEquals(3, world.sends(id).size)
        world.online()
        return world to id
    }

    @Test
    fun `within half a minute of the last send nothing is not delivered`() {
        val (world, id) = lostThreeTimes()
        assertEquals(Status.Unknown, world.status(id), "a look-up right after the send")
        while (world.now - world.sends(id).last().at < 29_000) {
            world.advance(1_000)
            assertEquals(Status.Unknown, world.status(id), "${world.now - world.sends(id).last().at} ms after the last send")
        }
        world.advance(3_000)
        assertEquals(Status.NotDelivered, world.status(id), "by itself, without another look-up")
    }

    @Test
    fun `a message that lands in that half minute is confirmed`() {
        val world = world(Hangs, NeverArrives, NeverArrives).apply { online() }
        val id = world.send("hello")
        val first = world.sends(id).single().command
        world.disconnect()
        repeat(2) { world.online(); world.advance(1_000) }
        world.online()
        world.advance(20_000)
        assertEquals(Status.Unknown, world.status(id))
        world.server.handle(first)
        world.stream()
        assertTrue(world.status(id).let { it == null || it == Status.Confirmed }, "${world.status(id)}")
    }

    @Test
    fun `it is measured from the last send`() {
        val world = world(NeverArrives, NeverArrives, NeverArrives).apply { online() }
        val id = world.send("hello")
        repeat(2) { world.offline(50); world.online() }
        assertEquals(3, world.sends(id).size)
        world.online()
        world.advance(25_000)
        assertEquals(Status.Unknown, world.status(id), "125 s after the first send, 25 s after the last")
        world.advance(6_000)
        assertEquals(Status.NotDelivered, world.status(id))
    }

    @Test
    fun `a restart does not forget when it was sent`() {
        val (world, id) = lostThreeTimes()
        world.advance(10_000)
        world.crash()
        world.online()
        assertEquals(Status.Unknown, world.status(id))
        world.advance(15_000)
        assertEquals(Status.Unknown, world.status(id), "${world.now - world.sends(id).last().at} ms after the last send")
        world.advance(16_000)
        assertEquals(Status.NotDelivered, world.status(id))
    }

    @Test
    fun `a 404 right after the send is not delivered after half a minute`() {
        for (isOvertaken in listOf(false, true)) {
            val world = world(NeverArrives).apply { online() }
            val id = world.send("hello")
            if (isOvertaken) world.send("next")
            world.delete(A)
            world.online()
            assertEquals(Status.Unknown, world.status(id), "overtaken $isOvertaken")
            world.advance(25_000)
            assertEquals(Status.Unknown, world.status(id), "overtaken $isOvertaken, 25 s later")
            world.waitForTheEnd()
            assertTrue(world.status(id) in setOf(Status.NotDelivered, Status.Rejected), "overtaken $isOvertaken: ${world.status(id)}")
        }
    }

    @Test
    fun `an overtaken message holds nothing up while it waits for its half minute`() {
        val world = world(NeverArrives).apply { online() }
        val first = world.send("first")
        val second = world.send("second")
        world.online()
        world.answer()
        world.stream()
        assertEquals(1, world.sends(second).size)
        assertEquals(Status.Unknown, world.status(first))
        world.waitForTheEnd()
        assertEquals(Status.NotDelivered, world.status(first))
    }

    // The store

    /** The row is stored, what must be written before the send fails. Then a minute passes in steps of 100 ms. */
    private fun failing(seconds: Int, eachStep: (OutboxWorld) -> Unit): OutboxWorld {
        val world = world().apply { online() }
        val calls = world.disk.calls
        world.disk.fails = { it > calls }
        world.send("hello")
        repeat(seconds * 10) {
            eachStep(world)
            world.advance(100)
        }
        assertTrue(world.sent.isEmpty())
        return world
    }

    private fun OutboxWorld.busyStream() {
        server.others(A, 1)
        server.others(B, 1)
        stream()
    }

    @Test
    fun `the store is tried again at fixed times, however much happens meanwhile`() {
        val quiet = failing(60) { }
        val busy = failing(60) { it.busyStream() }
        val start = quiet.disk.failures.first()
        val expected = quiet.disk.failures.map { it - start }
        val actual = busy.disk.failures.map { it - busy.disk.failures.first() }
        assertTrue(expected.size in 3..20, "tried ${expected.size} times in a minute: $expected")
        assertEquals(expected.size, actual.size, "$expected alone, $actual while the threads stream")
        for ((one, other) in expected.zip(actual)) assertTrue(kotlin.math.abs(one - other) <= 200, "$expected alone, $actual while the threads stream")
    }

    @Test
    fun `it backs off`() {
        val world = failing(600) { it.busyStream() }
        val waits = world.disk.failures.distinct().zipWithNext { a, b -> b - a }
        assertTrue(waits.size in 5..60, "${waits.size} waits in ten minutes")
        for ((one, next) in waits.zipWithNext()) assertTrue(next * 2 >= one, "a wait much shorter than the one before: $waits")
        assertTrue(waits.last() >= 4 * waits.first(), "$waits")
        assertTrue(waits.last() <= 120_000, "$waits")
    }

    @Test
    fun `when the store is well again the message goes out by itself`() {
        for (seconds in listOf(1, 20, 200)) {
            val world = failing(seconds) { it.busyStream() }
            world.disk.fails = { false }
            repeat(1_250) { if (world.sent.isEmpty()) { world.busyStream(); world.advance(100) } }
            assertEquals(1, world.sent.size, "two minutes after a store that failed for $seconds s")
            world.runClean(THREADS)
        }
    }

    @Test
    fun `after a success it starts with short waits again`() {
        val world = failing(120) { }
        world.disk.fails = { false }
        repeat(1_250) { if (world.sent.isEmpty()) world.advance(100) }
        world.answer()
        world.stream()
        world.disk.failures.clear()
        val calls = world.disk.calls
        world.disk.fails = { it > calls }
        world.send("another")
        repeat(100) { world.advance(100) }
        assertTrue(world.disk.failures.distinct().size >= 2, "ten seconds after a new failure: ${world.disk.failures}")
    }

    // The clock was set back

    private fun OutboxWorld.waiting(): List<String> {
        server.pending[A] = mutableSetOf("request-1")
        return listOf(requireNotNull(submit(AnswerRequest(A, "request-1", "accept"))), requireNotNull(stop(StopRun(B, "run-1"))))
    }

    @Test
    fun `an answer and a Stop with a negative age are too old`() {
        for (back in listOf(1_000L, 60_000L, 3_600_000L, 40 * DAY)) for (restart in listOf(false, true)) {
            val world = world()
            val ids = world.waiting()
            world.now -= back
            if (restart) world.crash()
            world.advance(0)
            assertEquals(listOf(Status.NotSent, Status.NotSent), ids.map { world.status(it) }, "$back ms, restart $restart")
            world.online()
            world.runClean(THREADS)
            assertTrue(world.sent.isEmpty(), "$back ms, restart $restart")
        }
    }

    @Test
    fun `also when nobody called tick before the connection came`() {
        val world = world()
        val ids = world.waiting()
        world.now -= 600_000
        world.online()
        world.advance(1_000)
        assertTrue(world.sent.isEmpty())
        assertEquals(listOf(Status.NotSent, Status.NotSent), ids.map { world.status(it) })
    }

    @Test
    fun `a message is not lost because the clock was set back`() {
        val world = world()
        val id = world.send("hello")
        world.now -= 3_600_000
        world.runClean(THREADS)
        assertEquals(1, world.sends(id).size)
    }
}
