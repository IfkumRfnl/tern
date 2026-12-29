package dev.terncode.testing.session

import dev.terncode.testing.golden.Golden
import dev.terncode.testing.golden.RawJson
import dev.terncode.testing.session.SessionWorld.Companion.shown
import dev.terncode.testing.suite.PropertySession
import dev.terncode.testing.suite.SYNCHRONIZED
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory

/**
 * Decision 008.10: only committed state is cached, with the cursor of that commit. Every session is compared with the same
 * values seen without any trouble, so nothing depends on how a core reduces them; that is what the goldens are for.
 */
abstract class SessionSuite(private val factory: EnvironmentFactory) {
    private fun world(session: ServerSession) = SessionWorld(factory).also { it.threads[session.id] = session.thread() }

    /** The cursor and view after every value, without trouble. */
    private fun commits(session: ServerSession): List<Pair<Long, String>> {
        val world = world(session)
        val open = world.open(session.id)
        val states = arrayListOf(shown(open))
        world.connect()
        states += shown(open)
        repeat(session.log.size) { world.happen(session.id); states += shown(open) }
        return states
    }

    private fun tests(body: (ServerSession, List<Pair<Long, String>>, Random) -> Unit): List<DynamicTest> = ServerSession.all().flatMap { session ->
        val commits by lazy { commits(session) }
        (1..SEEDS).map { seed -> DynamicTest.dynamicTest("${session.name}, seed $seed") { body(session, commits, Random(seed * 7919 + session.name.hashCode())) } }
    }

    /** The rest of the log happens, perhaps in several pieces, and the end must be the one without trouble. */
    private fun finish(world: SessionWorld, session: ServerSession, open: SessionUnderTest, commits: List<Pair<Long, String>>, how: String) {
        if (!world.isConnected) world.connect()
        world.pass(30)
        while (world.threads.getValue(session.id).position < session.log.size) world.happen(session.id)
        world.pass(30)
        assertEquals(commits.last(), shown(open), how)
        assertNull(open.error(), how)
    }

    /** The process ends. The next one shows what was saved before there is a connection: it must be a commit, then everything must come. */
    private fun coldStart(world: SessionWorld, session: ServerSession, commits: List<Pair<Long, String>>, how: String) {
        world.start()
        val open = world.open(session.id)
        assertTrue(shown(open) in commits, "$how: the cursor and the state that were saved never were together\n${shown(open)}")
        finish(world, session, open, commits, "$how, then a cold start")
    }

    @TestFactory
    fun `what was saved at any moment is a commit, and the next process goes on from it`() = tests { session, commits, random ->
        val world = world(session)
        val open = world.open(session.id)
        world.connect()
        repeat(random.nextInt(session.log.size + 1)) { world.happen(session.id); if (random.nextInt(4) == 0) world.pass(random.nextInt(4)) }
        if (random.nextBoolean()) open.close()
        coldStart(world, session, commits, "closed or killed at ${world.threads.getValue(session.id).position}")
    }

    @TestFactory
    fun `values that are held are not saved`() = tests { session, commits, random ->
        val world = world(session)
        val first = random.nextInt(session.log.size + 1)
        val open = world.open(session.id)
        world.connect()
        if (first > 0) world.happen(session.id, first)
        world.disconnect()
        val thread = world.threads.getValue(session.id).apply { position = minOf(session.log.size, first + 1 + random.nextInt(5)) }
        // As connect, but the replay stops short of `synchronized`.
        val streams = world.openWithoutServing()
        for (stream in streams) stream.sink.received(thread.since(stream.after))
        if (random.nextBoolean()) open.close() else world.clock.advance(random.nextLong(2_000))
        coldStart(world, session, commits, "held from $first to ${thread.position}")
    }

    @TestFactory
    fun `an event that cannot be read, then close and a cold start`() = tests { session, commits, random ->
        for ((kind, garble) in GARBLE) for (after in listOf(0, 2)) {
            val world = world(session)
            val open = world.open(session.id)
            world.connect()
            val cut = random.nextInt(session.log.size)
            if (cut > 0) world.happen(session.id, cut)
            var isFirst = true
            val count = minOf(session.log.size - cut, 1 + random.nextInt(3))
            world.happen(session.id, count) { value -> if (isFirst) garble(value).also { isFirst = false } else value }
            if (after > 0) world.pass(after)
            open.close()
            world.clock.advance(10_000)
            coldStart(world, session, commits, "$kind at $cut of $count, closed after $after s")
        }
    }

    @TestFactory
    fun `an event that cannot be read is fetched again`() = tests { session, commits, random ->
        for ((kind, garble) in GARBLE) {
            val world = world(session)
            val open = world.open(session.id)
            world.connect()
            val cut = random.nextInt(session.log.size)
            if (cut > 0) world.happen(session.id, cut)
            world.happen(session.id, 1, garble)
            finish(world, session, open, commits, "$kind at $cut")
        }
    }

    @TestFactory
    fun `a watcher that throws is not a stream error and loses nothing`() = tests { session, commits, random ->
        val world = world(session)
        val every = 1 + random.nextInt(3)
        var calls = 0
        val open = world.open(session.id) { if (++calls % every == 0) throw IllegalStateException("the screen fails") }
        world.connect()
        while (world.threads.getValue(session.id).position < session.log.size) {
            world.happen(session.id, minOf(1 + random.nextInt(3), session.log.size - world.threads.getValue(session.id).position))
        }
        assertEquals(commits.last(), shown(open))
        assertEquals(1, world.streams.size, "subscriptions")
        assertTrue(calls > 0)
        open.close()
        coldStart(world, session, commits, "with a watcher that throws")
    }

    @TestFactory
    fun `a connection that comes and goes while values are saved`() = tests { session, commits, random ->
        val world = world(session)
        val open = world.open(session.id)
        while (world.threads.getValue(session.id).position < session.log.size) {
            if (random.nextInt(3) == 0) world.disconnect()
            world.connectIfNot()
            world.happen(session.id)
            if (random.nextInt(3) == 0) world.pass(1)
        }
        assertEquals(commits.last(), shown(open))
        open.close()
        coldStart(world, session, commits, "after many connections")
    }

    private companion object {
        val SEEDS = Integer.getInteger("tern.seeds", 3)

        /** Right JSON of a known type with fields that are not, and text that is no JSON. The sequence stays readable in the first. */
        val GARBLE: Map<String, (String) -> String> = mapOf(
            "wrong fields" to { value ->
                """{"kind":"event","sequence":${RawJson.sequence(value)},"event":{"id":"event-x","threadId":"thread-gen","occurredAt":"2026-06-20T01:43:00.000Z","type":"turn-item.updated","payload":{"id":{},"type":"command_execution","ordinal":"first","status":[]}}}"""
            },
            "cut off" to { value -> value.dropLast(value.length / 3) },
            "a torn end" to { value -> value + "}" },
        )
    }
}

internal fun SessionWorld.connectIfNot() { if (!isConnected) connect() }

/** The socket opens and the subscriptions arrive, and the server has not answered yet. */
internal fun SessionWorld.openWithoutServing(): List<ServedStream> {
    val before = streams.size
    connectQuietly()
    return streams.drop(before).onEach { it.isServed = true }
}

/** A golden session as a server has it: a snapshot and the events after it. */
internal class ServerSession(val name: String, val id: String, val snapshot: String, val log: List<String>) {
    fun thread() = ServerThread(snapshot, log)

    companion object {
        /** In one state of these T3's `restoreCachedProjectionVisibility` shows another row than the state that was saved. */
        private val OWN_RESTORE = setOf("thread/queued-runs")

        private val sessions: List<ServerSession> by lazy {
            PropertySession.all("thread").mapNotNull { of(it.golden) }.filter { it.log.isNotEmpty() && it.name !in OWN_RESTORE }
        }

        fun all(): List<ServerSession> = sessions

        fun load(name: String): ServerSession = requireNotNull(of(Golden.load("thread", name)))

        /** Not those that end with a deletion: nothing is cached of a deleted thread. */
        private fun of(golden: Golden): ServerSession? {
            val values = golden.subscriptions.first()
            val log = values.drop(1).filter { it != SYNCHRONIZED && RawJson.sequence(it) != null }
            val isPlain = RawJson.kind(values.first()) == "snapshot" && log.none { "thread.deleted" in it }
            return if (isPlain) ServerSession(golden.name, golden.threadId!!, values.first(), log) else null
        }
    }
}
