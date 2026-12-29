package dev.terncode.testing.session

import dev.terncode.testing.session.SessionWorld.Companion.shown
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

/** Decision 011.15: a snapshot that never decodes shows "newer protocol" and is asked for again with growing waits. */
abstract class NeverDecodesSuite(private val factory: EnvironmentFactory) {
    private val replay = ServerSession.load("resume-replay")

    private fun world() = SessionWorld(factory).also { it.threads[replay.id] = replay.thread() }

    private fun tests(body: (String) -> Unit): List<DynamicTest> = BROKEN.map { (name, value) -> DynamicTest.dynamicTest(name) { body(value) } }

    private fun broken(value: String): (ValueSink) -> Unit = { it.received(listOf(value)) }

    private fun assertNewer(open: SessionUnderTest, where: String) =
        assertTrue(open.error().orEmpty().contains("newer protocol", ignoreCase = true), "$where the user reads \"${open.error()}\"")

    private fun alone(): Pair<Long, String> {
        val world = world()
        val open = world.open(replay.id)
        world.connect()
        return shown(open)
    }

    @TestFactory
    fun `the user reads that the protocol is newer, and is told so`() = tests { value ->
        val world = world()
        world.threads.getValue(replay.id).trouble = broken(value)
        var told = 0
        val open = world.open(replay.id) { told++ }
        world.connect()
        val before = told
        world.pass(30)
        assertNewer(open, "after 30 s")
        assertTrue(told > before || told > 0)
        world.pass(600)
        assertNewer(open, "after ten minutes")
    }

    @TestFactory
    fun `it is asked for again with growing waits`() = tests { value ->
        val world = world()
        world.threads.getValue(replay.id).trouble = broken(value)
        world.open(replay.id)
        world.connect()
        world.pass(900)
        val asked = world.streams.size
        assertTrue(asked in 5..80, "asked $asked times in 15 minutes")
        val waits = world.lookUps.fold(ArrayList<Long>()) { all, at -> all.also { if (it.isEmpty() || at - it.last() >= 200) it += at } }.zipWithNext { a, b -> b - a }
        for ((one, next) in waits.zipWithNext()) assertTrue(next * 2 >= one, "a wait much shorter than the one before: $waits")
        assertTrue(waits.takeLast(3).min() >= 8 * maxOf(250L, waits.first()) || waits.takeLast(3).min() >= 10_000, "the waits do not grow: $waits")
        assertTrue(waits.max() <= 300_000, "$waits")
    }

    @TestFactory
    fun `when it can be read it is shown, and the error is gone`() = tests { value ->
        val world = world()
        world.threads.getValue(replay.id).trouble = broken(value)
        val open = world.open(replay.id)
        world.connect()
        world.pass(120)
        world.threads.getValue(replay.id).trouble = null
        world.pass(310)
        assertEquals(alone(), shown(open))
        assertNull(open.error())
        assertEquals(1, world.openStreams.size)
    }

    @TestFactory
    fun `what was shown stays, and what was kept is not overwritten`() = tests { value ->
        val world = world()
        world.open(replay.id).also { world.connect(); world.happen(replay.id) }.close()
        world.disconnect()
        world.start()
        val open = world.open(replay.id)
        val before = shown(open)
        val kept = world.cached.toMap()
        world.threads.getValue(replay.id).trouble = broken(value)
        world.connect()
        world.pass(120)
        assertNewer(open, "after two minutes")
        assertEquals(before, shown(open))
        open.close()
        assertEquals(kept.keys, world.cached.keys)
        world.start()
        assertEquals(before, shown(world.open(replay.id)), "the next process")
    }

    @Test
    fun `other threads go on`() {
        val world = world()
        world.threads[replay.id + "-2"] = ServerThread("")
        world.threads.getValue(replay.id + "-2").trouble = broken(BROKEN.values.first())
        val open = world.open(replay.id)
        world.open(replay.id + "-2")
        world.connect()
        repeat(replay.log.size) { world.happen(replay.id); world.pass(5) }
        val end = SessionWorld(factory)
        end.threads[replay.id] = replay.thread().apply { position = log.size }
        val expected = end.open(replay.id).also { end.connect() }
        assertEquals(shown(expected), shown(open))
        assertNull(open.error())
        assertEquals(1, world.streams.count { it.threadId == replay.id })
    }

    @Test
    fun `a server that is busy is not called newer, nor is one value that cannot be read`() {
        val world = world()
        world.threads.getValue(replay.id).trouble = { it.failed("The T3 Code server database is busy (SQLITE_BUSY). Wait a moment, then retry.") }
        val open = world.open(replay.id)
        world.connect()
        world.pass(60)
        assertTrue(!open.error().orEmpty().contains("newer protocol", ignoreCase = true), "${open.error()}")
        world.threads.getValue(replay.id).trouble = null
        world.pass(310)
        world.happen(replay.id) { it.dropLast(it.length / 3) }
        world.pass(60)
        assertNull(open.error())
    }

    @Test
    fun `a new connection asks at once`() {
        val world = world()
        world.threads.getValue(replay.id).trouble = broken(BROKEN.values.first())
        val open = world.open(replay.id)
        world.connect()
        world.pass(600)
        world.disconnect()
        world.threads.getValue(replay.id).trouble = null
        world.connect()
        world.pass(2)
        assertEquals(alone(), shown(open))
        assertNull(open.error())
    }

    private companion object {
        val BROKEN = mapOf(
            "another shape" to """{"kind":"snapshot","snapshotSequence":100,"projection":[]}""",
            "a thread that is none" to """{"kind":"snapshot","snapshotSequence":100,"projection":{"thread":7,"runs":[],"messages":[],"turnItems":[],"visibleTurnItems":[]}}""",
            "cut off" to """{"kind":"snapshot","snapshotSequence":100,"projection":{"thread":{"id":"thread-g""",
        )
    }
}
