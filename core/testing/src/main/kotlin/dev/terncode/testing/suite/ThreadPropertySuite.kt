package dev.terncode.testing.suite

import dev.terncode.testing.CoreUnderTest
import dev.terncode.testing.StreamUnderTest
import dev.terncode.testing.golden.Golden
import dev.terncode.testing.golden.Play
import dev.terncode.testing.golden.RawJson
import dev.terncode.testing.golden.Step
import java.time.Duration
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory

/** What must hold for every thread stream, whatever algorithm is behind it. */
abstract class ThreadPropertySuite(private val core: () -> CoreUnderTest) {
    /** Only a snapshot may lower the cursor, and then to its own sequence (T3 `threads.ts` `applyItemLocked`). */
    @TestFactory
    fun `the cursor never goes back, except to the sequence of a snapshot`(): List<DynamicTest> =
        Golden.all("thread").map { golden ->
            DynamicTest.dynamicTest(golden.name) {
                val play = Play(core(), golden.threadId)
                var before = 0L
                var snapshots = setOf<Long>()
                for (step in golden.steps) when (step) {
                    is Step.Subscribe -> { play.subscribe(); snapshots = emptySet() }
                    is Step.Value -> {
                        RawJson.snapshotSequence(step.raw)?.let { snapshots = snapshots + it }
                        play.stream.receive(step.raw)
                        val now = play.stream.cursor()
                        assertTrue(now >= (snapshots + before).min()) { "from $before to $now" }
                        if (snapshots.isEmpty()) assertTrue(now >= before) { "from $before to $now without a snapshot" }
                        before = now
                    }
                    else -> Unit
                }
            }
        }

    @TestFactory
    fun `nothing that arrives before synchronized is visible`(): List<DynamicTest> =
        PropertySession.all("thread").map { session ->
            DynamicTest.dynamicTest(session.golden.name) {
                val play = Play(core(), session.golden.threadId)
                play.subscribe()
                val empty = play.snapshot()
                for (value in (session.opening + session.live).filter { it != SYNCHRONIZED }) {
                    play.stream.receive(value)
                    assertUnchanged(empty, play, "held value is visible")
                }
                play.stream.receive(SYNCHRONIZED)
                session.checkEnd(play, "everything held")
            }
        }

    @TestFactory
    fun `looking at the state after every value changes nothing`(): List<DynamicTest> =
        PropertySession.all("thread").map { session ->
            DynamicTest.dynamicTest(session.golden.name) {
                val quiet = session.open(core())
                session.live.forEach(quiet.stream::receive)
                session.checkEnd(quiet, "never looked at")
                val watched = session.open(core())
                session.live.forEach { watched.stream.receive(it); watched.snapshot() }
                session.checkEnd(watched, "looked at after every value")
            }
        }

    /** A subscription may end anywhere. The next one replays what the cursor does not cover, and perhaps more. */
    @TestFactory
    fun `reconnecting at any point leads to the same state`(): List<DynamicTest> =
        seeded(PropertySession.all("thread")) { session, random ->
            val play = session.open(core())
            var next = 0
            while (next < session.live.size) {
                val upTo = minOf(session.live.size, next + 1 + random.nextInt(8))
                for (i in next until upTo) play.stream.receive(session.live[i])
                next = resume(play, session, random, seen = upTo)
            }
            session.checkEnd(play, "reconnected many times")
        }

    /** Returns how many live values are applied now. */
    private fun resume(play: Play, session: PropertySession, random: Random, seen: Int): Int {
        val cursor = play.stream.cursor()
        val missed = minOf(session.live.size, seen + random.nextInt(4))
        val overlap = random.nextInt(0, 3)
        var stream = play.subscribe()
        assertEquals(cursor, stream.cursor(), "a new subscription keeps the cursor")
        val replay = session.live.take(missed).filterIndexed { i, value -> i >= seen - overlap || (RawJson.sequence(value) ?: 0) > cursor }
        if (random.nextInt(3) == 0) {
            replay.take(random.nextInt(replay.size + 1)).forEach(stream::receive)
            stream = play.subscribe()
        }
        replay.forEach(stream::receive)
        stream.receive(SYNCHRONIZED)
        return missed
    }

    @TestFactory
    fun `an abandoned opening leaves nothing behind`(): List<DynamicTest> =
        seeded(PropertySession.all("thread")) { session, random ->
            val play = Play(core(), session.golden.threadId)
            play.subscribe()
            val empty = play.snapshot()
            session.opening.dropLast(1).take(random.nextInt(session.opening.size)).forEach(play.stream::receive)
            play.subscribe()
            assertUnchanged(empty, play, "held values of the first attempt")
            (session.opening + session.live).forEach(play.stream::receive)
            session.checkEnd(play, "second attempt")
        }

    @TestFactory
    fun `a repeated or older sequence changes nothing`(): List<DynamicTest> =
        seeded(PropertySession.all("thread")) { session, random ->
            val play = session.open(core())
            for ((index, value) in session.live.withIndex()) {
                play.stream.receive(value)
                if (random.nextInt(3) != 0) continue
                val old = session.live[random.nextInt(index + 1)]
                if ((RawJson.sequence(old) ?: continue) > play.stream.cursor()) continue
                val before = play.snapshot()
                play.stream.receive(old)
                assertUnchanged(before, play, "repeated $old")
            }
            session.checkEnd(play, "with repeated values")
        }

    @TestFactory
    fun `unknown types advance the cursor and change nothing else`(): List<DynamicTest> =
        seeded(PropertySession.all("thread")) { session, random ->
            val play = session.open(core())
            for (index in 0..session.live.size) {
                injectUnknown(play, session, index, random)
                if (index < session.live.size) play.stream.receive(session.live[index])
            }
            val end = session.golden.end
            val view = play.snapshot()
            assertEquals(end.cursor + 1, view.cursor, "the last value was unknown")
            Play.check(CursorOf(play.stream, end.cursor), end, "${session.golden.name}, with unknown types")
        }

    /** Uses a sequence the session skipped; at the end any is free. */
    private fun injectUnknown(play: Play, session: PropertySession, index: Int, random: Random) {
        val atEnd = index == session.live.size
        val free = play.stream.cursor() + 1
        if (!atEnd && (random.nextInt(2) == 0 || free >= (RawJson.sequence(session.live[index]) ?: return))) return
        val before = play.snapshot()
        play.stream.receive(UNKNOWN[random.nextInt(UNKNOWN.size)].replace("SEQ", free.toString()).replace("THREAD", session.golden.threadId!!))
        assertEquals(before.copy(cursor = free), play.snapshot(), "unknown type")
    }

    @TestFactory
    fun `values of an ended subscription change nothing`(): List<DynamicTest> =
        seeded(PropertySession.all("thread").filter { it.live.isNotEmpty() }) { session, random ->
            val play = session.open(core())
            val ended = play.stream
            val cut = random.nextInt(session.live.size)
            session.live.take(cut).forEach(ended::receive)
            play.subscribe()
            val before = play.snapshot()
            (session.live.drop(cut) + SYNCHRONIZED).forEach(ended::receive)
            assertUnchanged(before, play, "the ended subscription still works")
            (session.live.drop(cut) + SYNCHRONIZED).forEach(play.stream::receive)
            session.checkEnd(play, "after late values")
        }

    /** A value that cannot be read must not move the cursor, or the next subscription would skip it. */
    @TestFactory
    fun `malformed values change nothing and a new snapshot recovers`(): List<DynamicTest> =
        seeded(PropertySession.all("thread").filter { it.live.isNotEmpty() }) { session, random ->
            for (bad in Malformed.of(session.live[random.nextInt(session.live.size)], random)) {
                val play = session.open(core())
                val before = play.snapshot()
                receiveBad(play.stream, bad)
                assertEquals(before.withoutSync(), play.snapshot().withoutSync(), "malformed: ${bad.take(80)}")
                play.subscribe()
                (session.opening + session.live).forEach(play.stream::receive)
                session.checkEnd(play, "after a malformed value")
            }
        }

    @TestFactory
    fun `threads do not touch each other`(): List<DynamicTest> =
        PropertySession.all("recorded").filter { it.golden.threadId != null && it.live.isNotEmpty() }.map { session ->
            DynamicTest.dynamicTest(session.golden.name) {
                val one = core()
                val other = Play(one, "another-thread").also { it.subscribe() }
                val before = other.snapshot()
                val play = session.open(one)
                session.live.forEach(play.stream::receive)
                session.checkEnd(play, "beside another thread")
                assertUnchanged(before, other, "the other thread")
            }
        }

    private companion object {
        val UNKNOWN = listOf(
            """{"kind":"event","sequence":SEQ,"event":{"id":"e","threadId":"THREAD","occurredAt":"2026-06-20T00:00:00.000Z","type":"thread.levitated","payload":{"id":"x"}}}""",
            """{"kind":"event","sequence":SEQ,"event":{"type":"cosmic.ray"}}""",
            """{"kind":"event","sequence":SEQ,"event":{"id":"e","threadId":"THREAD","occurredAt":"2026-06-20T00:00:00.000Z","type":"turn-item.updated","payload":{"type":"telepathy","id":"item-1"}}}""",
        )

        /** Errors such as a stack overflow or a hang are failures, an exception is the core's way to say "resubscribe". */
        fun receiveBad(stream: StreamUnderTest, bad: String) = assertTimeoutPreemptively(Duration.ofSeconds(10)) {
            try { stream.receive(bad) } catch (_: Exception) { }
        }
    }

    private class CursorOf(stream: StreamUnderTest, private val shown: Long) : StreamUnderTest by stream {
        override fun cursor() = shown
    }
}
