package dev.terncode.testing.session

import dev.terncode.testing.golden.RawJson
import dev.terncode.testing.session.SessionWorld.Companion.shown
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory

/**
 * Decision 008.10 for a value that can be read and not applied: a batch is a commit or nothing, what is kept is a commit, and
 * the next subscription asks for a snapshot (PLAN.md 4.3 "Force a snapshot ... applying an event failed").
 */
abstract class CommitSuite(private val factory: EnvironmentFactory) {
    private class Case(val session: ServerSession, val cut: Int, val count: Int, val at: Int)

    private fun tests(body: (Case) -> Unit): List<DynamicTest> = ServerSession.all().filter(::isInOrder).flatMap { session ->
        (1..SEEDS).map { seed ->
            val random = Random(seed * 104_729 + session.name.hashCode())
            val count = minOf(session.log.size, 1 + random.nextInt(4))
            val case = Case(session, random.nextInt(session.log.size - count + 1), count, random.nextInt(count))
            DynamicTest.dynamicTest("${session.name}, seed $seed: ${case.at} of $count after ${case.cut}") { body(case) }
        }
    }

    /** A sequence that comes again is not applied, so it cannot fail either. */
    private fun isInOrder(session: ServerSession): Boolean {
        val sequences = session.log.map { RawJson.sequence(it)!! }
        return sequences.size > 1 && sequences.first() > RawJson.snapshotSequence(session.snapshot)!! && sequences.zipWithNext().all { (a, b) -> a < b }
    }

    private class Opened(val world: SessionWorld, val open: SessionUnderTest) { var told = 0 }

    /** Live, with everything up to the cut. */
    private fun live(case: Case): Opened {
        val world = SessionWorld(factory)
        world.threads[case.session.id] = case.session.thread()
        lateinit var opened: Opened
        opened = Opened(world, world.open(case.session.id) { if (world.isConnected) opened.told++ })
        world.connect()
        if (case.cut > 0) world.happen(case.session.id, case.cut)
        return opened
    }

    private fun commits(case: Case): List<Pair<Long, String>> {
        val world = SessionWorld(factory)
        world.threads[case.session.id] = case.session.thread()
        val open = world.open(case.session.id)
        val states = arrayListOf(shown(open))
        world.connect()
        states += shown(open)
        repeat(case.session.log.size) { world.happen(case.session.id); states += shown(open) }
        return states
    }

    private fun finish(world: SessionWorld, case: Case, open: SessionUnderTest, expected: Pair<Long, String>) {
        world.pass(30)
        while (world.threads.getValue(case.session.id).position < case.session.log.size) world.happen(case.session.id)
        world.pass(30)
        assertEquals(expected, shown(open))
        assertNull(open.error())
    }

    @TestFactory
    fun `a batch that cannot be applied shows nothing of itself`() = tests { case ->
        val opened = live(case)
        val before = shown(opened.open)
        opened.world.happenWithPoison(case.session.id, case.count, case.at)
        assertEquals(before, shown(opened.open))
    }

    @TestFactory
    fun `then a snapshot is asked for, and all is well`() = tests { case ->
        val opened = live(case)
        val expected = commits(case).last()
        val streams = opened.world.streams.size
        opened.world.happenWithPoison(case.session.id, case.count, case.at)
        opened.world.pass(30)
        assertTrue(opened.world.streams.size > streams, "nothing was asked for")
        assertNull(opened.world.streams[streams].after, "it resumed behind a value it could not apply")
        finish(opened.world, case, opened.open, expected)
    }

    @TestFactory
    fun `what is kept after it is a commit`() = tests { case ->
        val commits = commits(case)
        for (wait in listOf(0L, 100L, 2_000L)) {
            val opened = live(case)
            val world = opened.world
            world.happenWithPoison(case.session.id, case.count, case.at)
            // The process is killed, or the thread is left, before the server has sent it again.
            world.clock.advance(wait)
            if (wait != 100L) opened.open.close()
            world.start()
            val next = world.open(case.session.id)
            assertTrue(shown(next) in commits, "after $wait ms: the cursor and the state that were kept never were together\n${shown(next)}")
            world.connect()
            finish(world, case, next, commits.last())
        }
    }

    @TestFactory
    fun `values that were held and cannot be applied leave what was shown`() = tests { case ->
        val opened = live(case)
        val world = opened.world
        val before = shown(opened.open)
        world.disconnect()
        val thread = world.threads.getValue(case.session.id)
        val values = thread.log.subList(thread.position, thread.position + case.count)
        thread.position += case.count
        val stream = world.openWithoutServing().last()
        if (stream.after == null) return@tests // This thread is always opened from a snapshot.
        stream.sink.receivedWithPoison(values, case.at)
        stream.sink.received(listOf(dev.terncode.testing.suite.SYNCHRONIZED))
        assertEquals(before, shown(opened.open))
        finish(world, case, opened.open, commits(case).last())
    }

    private companion object {
        val SEEDS = Integer.getInteger("tern.seeds", 3)
    }
}
