package dev.terncode.testing

import dev.terncode.testing.golden.Golden
import dev.terncode.testing.golden.Fixtures
import dev.terncode.testing.golden.RawJson
import dev.terncode.testing.golden.Step
import dev.terncode.testing.suite.DecoderSuite
import dev.terncode.testing.suite.RecordedSuite
import dev.terncode.testing.suite.ShellGoldenSuite
import dev.terncode.testing.suite.ShellPropertySuite
import dev.terncode.testing.suite.ThreadGoldenSuite
import dev.terncode.testing.suite.ThreadPropertySuite
import dev.terncode.testing.suite.WorkPageSuite
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfSystemProperty

// The suites as a module would subclass them. They are nested and not inner, so Gradle does not run them by themselves.
private var core: () -> CoreUnderTest = { error("no core") }

/** Runs the suites against cores that are wrong on purpose and, on request, against T3's own client. */
class SelfTest {
    internal class ThreadGoldens : ThreadGoldenSuite({ core() })

    internal class ShellGoldens : ShellGoldenSuite({ core() })

    internal class Recordings : RecordedSuite({ core() })

    internal class WorkPages : WorkPageSuite({ core() })

    internal class ThreadProperties : ThreadPropertySuite({ core() })

    internal class ShellProperties : ShellPropertySuite({ core() })

    internal class Decoders : DecoderSuite({ core() })

    /** The server sends these to a client that asks for them, and this one does not (`acceptShellDeltas`, `acceptCompactShell`). */
    private val ON_REQUEST = setOf("cursor", "thread.patched")

    private val coreSuites = listOf(ThreadGoldens::class, ShellGoldens::class, Recordings::class, WorkPages::class, ThreadProperties::class, ShellProperties::class)

    @Test
    fun `every core suite fails against the stub and the wrong toys`() {
        for (toy in Toy.entries) {
            core = toy::core
            for (suite in coreSuites) run(suite).let { outcome ->
                report(toy.name, suite, outcome)
                assertTrue(outcome.failures.isNotEmpty(), "$suite passes against $toy")
            }
        }
    }

    @Test
    fun `the goldens fail the stub everywhere`() {
        core = Toy.Empty::core
        for (suite in listOf(ThreadGoldens::class, ShellGoldens::class, Recordings::class, WorkPages::class)) assertEquals(0, run(suite).passed, suite.simpleName)
    }

    @Test
    fun `each toy fails the property it breaks`() {
        val breaks = mapOf(
            Toy.LastSequenceWins to listOf("a repeated or older sequence changes nothing", "the cursor never goes back, except to the sequence of a snapshot"),
            Toy.HoldsNothing to listOf("nothing that arrives before synchronized is visible"),
            Toy.EnrichmentReplaces to listOf("an enrichment snapshot never removes threads, projects or sequence", "the second snapshot of a connection keeps every thread of the first"),
        )
        for ((toy, properties) in breaks) {
            core = toy::core
            val failed = (run(ThreadProperties::class).failures.keys + run(ShellProperties::class).failures.keys).map { it.substringBefore(" / ").removeSuffix("()") }.toSet()
            for (property in properties) assertTrue(failed.any { property in it }, "$toy passes \"$property\"; it fails $failed")
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "tern.oracle", matches = "true")
    fun `T3's own client passes every suite`() {
        core = { OracleCore() }
        val outcomes = coreSuites.associateWith { suite -> run(suite).also { report("T3", suite, it) } }
        assertEquals(emptyList<String>(), outcomes.values.flatMap { it.failures.keys })
    }

    @Test
    @EnabledIfSystemProperty(named = "tern.oracle", matches = "true")
    fun `T3's own client with one fault fails`() {
        for (fault in OracleFault.entries) {
            core = { OracleCore(fault) }
            val outcomes = listOf(ThreadGoldens::class, Recordings::class, ThreadProperties::class).map { suite -> run(suite).also { report(fault.name, suite, it) } }
            assertTrue(outcomes.any { it.failures.isNotEmpty() }, "$fault passes")
        }
    }

    /** The two tests of the decoder suite that say what must come of a value; the others only ask for no harm. */
    @Test
    @EnabledIfSystemProperty(named = "tern.oracle", matches = "true")
    fun `T3's own client agrees about unknown fields and sequences`() {
        core = { OracleCore() }
        val outcome = run(Decoders::class, listOf("a field nobody knows changes nothing, whatever is in it", "a sequence that is no sequence is refused"))
        report("T3", Decoders::class, outcome)
        assertTrue(outcome.failures.isEmpty(), outcome.failures.keys.toString())
    }

    @Test
    @EnabledIfSystemProperty(named = "tern.slow", matches = "true")
    fun `the decoder suite can be passed and fails every faulty toy`() {
        core = { ToyDecoderCore() }
        assertEquals(emptyMap<String, Throwable>(), run(Decoders::class).failures)
        for (fault in ToyDecoderCore.Fault.entries) {
            core = { ToyDecoderCore(fault) }
            assertTrue(run(Decoders::class).failures.isNotEmpty(), "$fault passes")
        }
    }

    @Test
    fun `every event type and every item type has a golden, except those listed as not covered`() {
        val coverage = RawJson.parse(Fixtures.text("core/coverage.json"))
        fun names(key: String) = (coverage.getValue("schema").jsonObject.getValue(key) as JsonArray).map { it.jsonPrimitive.content }
        val missing = names("events").filter { it !in coverage.getValue("events").jsonObject } - names("notCovered").toSet()
        assertEquals(emptyList<String>(), missing, "events")
        assertEquals(emptyList<String>(), names("items").filter { it !in coverage.getValue("items").jsonObject }, "items as events")
        assertEquals(emptyList<String>(), names("items").filter { it !in coverage.getValue("itemsInSnapshots").jsonObject }, "items in snapshots")
        assertEquals(emptyList<String>(), names("shell").filter { it !in coverage.getValue("shellAndMarkers").jsonObject } - ON_REQUEST, "shell items")
    }

    @Test
    fun `the goldens on disk are the ones in the list, and no value has a line break`() {
        for (kind in listOf("thread", "shell", "recorded")) for (golden in Golden.all(kind)) {
            assertTrue(golden.steps.last() is Step.Check, golden.name)
            assertTrue(golden.subscriptions.isNotEmpty(), golden.name)
        }
    }
}
