package dev.terncode.testing.session

import dev.terncode.testing.golden.Golden
import dev.terncode.testing.golden.RawJson
import dev.terncode.testing.golden.Step
import dev.terncode.testing.session.SessionWorld.Companion.shown
import dev.terncode.testing.suite.SYNCHRONIZED
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

/** Decision 008.11: a closed or replaced session can neither publish nor save, whatever still arrives for it. */
abstract class SessionEndSuite(private val factory: EnvironmentFactory) {
    /** Something that arrives late: [ask] brings a session to the point where it waits, and returns the late arrival. */
    private class Late(val name: String, val session: ServerSession, val ask: (SessionWorld, SessionUnderTest) -> (() -> Unit))

    private class Opened(val world: SessionWorld, val session: ServerSession) {
        var told = 0
        val open = world.open(session.id) { told++ }
    }

    private fun opened(late: Late): Opened {
        val world = SessionWorld(factory)
        world.threads[late.session.id] = late.session.thread()
        world.holdsAnswers = late.name == CACHE
        return Opened(world, late.session)
    }

    private fun tests(body: (Late) -> Unit): List<DynamicTest> = lates().map { late -> DynamicTest.dynamicTest(late.name) { body(late) } }

    @TestFactory
    fun `after close nothing is told, saved or asked`() = tests { late ->
        val opened = opened(late)
        val arrive = late.ask(opened.world, opened.open)
        opened.open.close()
        val before = snapshot(opened)
        arrive()
        opened.world.pass(600)
        assertEquals(before, snapshot(opened))
        assertTrue(opened.world.openStreams.isEmpty(), "it left its stream open")
    }

    /** Everything the outside world can notice. */
    private fun snapshot(opened: Opened) =
        mapOf("told" to opened.told, "saves" to opened.world.saves.size, "streams" to opened.world.streams.size, "asked" to opened.world.asks)

    @TestFactory
    fun `after close and reopen nothing reaches the new session`() = tests { late ->
        val opened = opened(late)
        val world = opened.world
        val arrive = late.ask(world, opened.open)
        opened.open.close()
        world.holdsAnswers = false
        val second = world.open(late.session.id)
        world.connectIfNot()
        world.settle()
        world.pass(30)
        checkUntouched(opened, second, arrive)
    }

    @TestFactory
    fun `after a second open without close nothing of the first reaches the second, and closing the first does not close it`() = tests { late ->
        val opened = opened(late)
        val world = opened.world
        val arrive = late.ask(world, opened.open)
        world.holdsAnswers = false
        val second = world.open(late.session.id)
        world.connectIfNot()
        world.settle()
        world.pass(30)
        // Two handles on one stream are fine, and then nothing is late.
        val isShared = world.openStreams.size == 1 && world.streams.size == 1
        if (!isShared) return@tests checkUntouched(opened, second, arrive)
        opened.open.close()
        checkGoesOn(opened, second)
    }

    private fun checkUntouched(opened: Opened, second: SessionUnderTest, arrive: () -> Unit) {
        val world = opened.world
        val before = shown(second)
        val told = opened.told
        val saves = world.saves.size
        val streams = world.streams.size
        arrive()
        world.pass(30)
        assertEquals(before, shown(second), "the new session")
        assertEquals(saves, world.saves.size, "saves")
        assertEquals(streams, world.streams.size, "subscriptions")
        assertEquals(told, opened.told, "the old watcher was told")
        opened.open.close()
        checkGoesOn(opened, second)
    }

    /** The second session sees the rest of the log as one that was alone. */
    private fun checkGoesOn(opened: Opened, second: SessionUnderTest) {
        val world = opened.world
        val told = opened.told
        val thread = world.threads.getValue(opened.session.id)
        while (thread.position < thread.log.size) world.happen(opened.session.id)
        assertEquals(alone(opened.session), shown(second))
        assertEquals(1, world.openStreams.size, "open streams")
        assertEquals(told, opened.told, "the closed watcher was told")
        second.close()
        assertTrue(world.openStreams.isEmpty(), "the last close ends the stream")
    }

    private fun alone(session: ServerSession): Pair<Long, String> {
        val world = SessionWorld(factory)
        world.threads[session.id] = session.thread().apply { position = log.size }
        val open = world.open(session.id)
        world.connect()
        return shown(open)
    }

    @Test
    fun `a cache that answers after the stream does not take anything back`() {
        val session = ServerSession.load("resume-replay")
        val world = SessionWorld(factory)
        val thread = session.thread().also { world.threads[session.id] = it }
        world.open(session.id).also { world.connect() }.close()
        assertTrue(world.cached.isNotEmpty(), "nothing was saved")
        world.disconnect()
        world.start()
        world.holdsAnswers = true
        val open = world.open(session.id)
        thread.position = thread.log.size
        world.connect()
        world.holdsAnswers = false
        world.held.toList().forEach { it() }
        world.settle()
        world.pass(5)
        assertEquals(alone(session), shown(open))
    }

    @Test
    fun `closing twice is closing once`() {
        val session = ServerSession.load("resume-replay")
        val world = SessionWorld(factory)
        world.threads[session.id] = session.thread()
        val first = world.open(session.id)
        world.connect()
        first.close()
        val second = world.open(session.id)
        world.settle()
        first.close()
        world.happen(session.id, session.log.size)
        assertEquals(alone(session), shown(second))
    }

    private fun lates(): List<Late> {
        val replay = ServerSession.load("resume-replay")
        val live = listOf(
            Late("a value", replay) { world, _ -> world.connect(); val stream = world.streams.last(); { stream.sink.received(listOf(replay.log.first())) } },
            Late("a broken value", replay) { world, _ -> world.connect(); val stream = world.streams.last(); { stream.sink.received(listOf("{\"kind\":\"event\",\"sequence\":")) } },
            Late("a failure", replay) { world, _ -> world.connect(); val stream = world.streams.last(); { stream.sink.failed("the stream broke") } },
            Late("synchronized", replay) { world, _ ->
                val stream = world.openWithoutServing().last()
                stream.sink.received(listOf(replay.snapshot));
                { stream.sink.received(listOf(SYNCHRONIZED)) }
            },
            Late("a snapshot of another socket", replay) { world, _ ->
                val stream = world.openWithoutServing().last();
                { stream.sink.received(listOf(replay.snapshot, replay.log.first(), SYNCHRONIZED)) }
            },
            Late("a save that waits", replay) { world, _ -> world.connect(); world.happen(replay.id); { } },
            Late("a retry that waits", replay) { world, _ ->
                world.connect()
                world.streams.last().sink.failed("the stream broke");
                { }
            },
        )
        return live + listOf(cache(replay), history(), turnItem())
    }

    /** The first process saves, the second asks for it. */
    private fun cache(session: ServerSession) = Late(CACHE, session) { world, _ ->
        { world.held.toList().also { world.held.clear() }.forEach { it() } }
    }

    private fun history(): Late {
        val session = ServerSession.load("history")
        val page = Golden.load("thread", "history").steps.filterIsInstance<Step.History>().first().page
        return Late("a history page", session) { world, open ->
            world.historyPage = page
            world.connect()
            world.holdsAnswers = true
            open.loadEarlier()
            check(world.held.isNotEmpty()) { "it did not ask for the page before the window" };
            { world.held.toList().also { world.held.clear() }.forEach { it() } }
        }
    }

    /** An item that runs, and what the server says about it later. */
    private fun turnItem(): Late {
        val all = ServerSession.load("every-item-event")
        val done = all.log.indexOfFirst { "\"type\":\"command_execution\"" in it && "\"status\":\"completed\"" in it }
        val session = ServerSession(all.name, all.id, all.snapshot, all.log.take(done))
        return Late("a turn item", session) { world, open ->
            world.turnItem = RawJson.parse(all.log[done]).getValue("event").jsonObject.getValue("payload").toString()
            world.connect()
            world.happen(session.id, session.log.size)
            world.holdsAnswers = true
            open.reconcilePendingWork()
            check(world.held.isNotEmpty()) { "it did not ask for the item that runs" };
            { world.held.toList().also { world.held.clear() }.forEach { it() } }
        }
    }

    private companion object {
        const val CACHE = "a cache answer"
    }
}
