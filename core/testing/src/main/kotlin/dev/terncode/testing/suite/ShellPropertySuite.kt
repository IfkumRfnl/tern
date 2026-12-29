package dev.terncode.testing.suite

import dev.terncode.testing.CoreUnderTest
import dev.terncode.testing.golden.Golden
import dev.terncode.testing.golden.Play
import dev.terncode.testing.golden.RawJson
import dev.terncode.testing.golden.Step
import dev.terncode.testing.golden.Views
import java.time.Duration
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory

/** What must hold for the shell stream, whatever algorithm is behind it (S1 "Section 2.6" point 2, PLAN.md 4.3). */
abstract class ShellPropertySuite(private val core: () -> CoreUnderTest) {
    private fun sessions() = PropertySession.all("shell") + PropertySession.all("recorded").filter { it.golden.threadId == null }

    @TestFactory
    fun `an enrichment snapshot never removes threads, projects or sequence`(): List<DynamicTest> =
        seeded(sessions()) { session, random ->
            val play = session.open(core())
            for (value in session.live) {
                play.stream.receive(value)
                if (random.nextInt(4) != 0) continue
                val before = play.snapshot()
                val roots = listOf("[]", "[\"/nowhere\"]")[random.nextInt(2)]
                val sequence = before.cursor + random.nextInt(-5, 5).coerceAtLeast(-before.cursor.toInt())
                play.stream.receive("""{"kind":"snapshot","snapshot":{"schemaVersion":2,"snapshotSequence":$sequence,"threads":[],"archivedThreads":[],"projects":[]},"resolvedRepositoryIdentityRoots":$roots}""")
                assertUnchanged(before, play, "an empty enrichment")
            }
            session.checkEnd(play, "with more enrichment")
        }

    @TestFactory
    fun `the second snapshot of a connection keeps every thread of the first`(): List<DynamicTest> =
        Golden.all("recorded").filter { it.threadId == null }.map { golden ->
            DynamicTest.dynamicTest(golden.name) {
                val play = Play(core(), null).also { it.subscribe() }
                val (first, second) = golden.subscriptions.first()
                assertTrue(RawJson.isEnrichment(second), "the recording starts with a full and an enrichment snapshot")
                play.stream.receive(first)
                val threads = ids(play)
                assertEquals(idsIn(first), threads, "the first snapshot")
                play.stream.receive(second)
                assertEquals(threads, ids(play), "after the second")
            }
        }

    private fun ids(play: Play): List<String> =
        (Views.normalize(play.stream.view())["threads"] as? JsonArray).orEmpty().map { it.jsonObject.getValue("id").jsonPrimitive.content }

    private fun idsIn(snapshot: String): List<String> =
        (RawJson.parse(snapshot).getValue("snapshot").jsonObject.getValue("threads") as JsonArray).map { it.jsonObject.getValue("id").jsonPrimitive.content }.sorted()

    @TestFactory
    fun `the cursor never goes back, except to the sequence of a full snapshot`(): List<DynamicTest> =
        (Golden.all("shell") + Golden.all("recorded").filter { it.threadId == null }).map { golden ->
            DynamicTest.dynamicTest(golden.name) {
                val play = Play(core(), null)
                var before = 0L
                for (step in golden.steps) when (step) {
                    is Step.Subscribe -> play.subscribe()
                    is Step.Value -> {
                        play.stream.receive(step.raw)
                        val now = play.stream.cursor()
                        val full = RawJson.snapshotSequence(step.raw).takeUnless { RawJson.isEnrichment(step.raw) && before > 0 }
                        if (full != null) assertEquals(full, now, "a full snapshot sets the cursor") else assertTrue(now >= before) { "from $before to $now" }
                        before = now
                    }
                    else -> Unit
                }
            }
        }

    @TestFactory
    fun `a repeated or older sequence changes nothing`(): List<DynamicTest> =
        seeded(sessions()) { session, random ->
            val play = session.open(core())
            for ((index, value) in session.live.withIndex()) {
                play.stream.receive(value)
                val old = session.live[random.nextInt(index + 1)]
                if ((RawJson.sequence(old) ?: continue) > play.stream.cursor()) continue
                val before = play.snapshot()
                play.stream.receive(old)
                assertUnchanged(before, play, "repeated $old")
            }
            session.checkEnd(play, "with repeated values")
        }

    @TestFactory
    fun `reconnecting at any point leads to the same state`(): List<DynamicTest> =
        seeded(sessions()) { session, random ->
            val play = session.open(core())
            var applied = 0
            while (applied < session.live.size) {
                val upTo = minOf(session.live.size, applied + 1 + random.nextInt(10))
                for (i in applied until upTo) play.stream.receive(session.live[i])
                val ended = play.stream
                val before = play.snapshot().cursor
                play.subscribe()
                assertEquals(before, play.stream.cursor(), "a new subscription keeps the cursor")
                session.live.drop(upTo).take(2).forEach(ended::receive)
                assertEquals(before, play.stream.cursor(), "the ended subscription still works")
                session.live.take(upTo).filter { RawJson.kind(it) != "snapshot" }.takeLast(random.nextInt(4)).forEach(play.stream::receive)
                play.stream.receive(SYNCHRONIZED)
                applied = upTo
            }
            session.checkEnd(play, "reconnected many times")
        }

    /** T3's decoder refuses an unknown shell item and its client resubscribes, so only "no harm" is required. */
    @TestFactory
    fun `unknown and malformed values change nothing and a new snapshot recovers`(): List<DynamicTest> =
        seeded(sessions().filter { it.live.isNotEmpty() }) { session, random ->
            val bad = Malformed.of(session.live[random.nextInt(session.live.size)], random) + """{"kind":"thread.levitated","sequence":99999999}"""
            for (value in bad) {
                val play = session.open(core())
                val before = play.snapshot()
                assertTimeoutPreemptively(Duration.ofSeconds(10)) { try { play.stream.receive(value) } catch (_: Exception) { } }
                assertEquals(before.withoutSync().view, play.snapshot().withoutSync().view, "bad value: ${value.take(80)}")
                assertTrue(play.stream.cursor() >= before.cursor, "the cursor went back")
                play.subscribe()
                (session.opening + session.live).forEach(play.stream::receive)
                session.checkEnd(play, "after a bad value")
            }
        }
}
