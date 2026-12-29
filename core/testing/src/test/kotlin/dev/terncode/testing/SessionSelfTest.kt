package dev.terncode.testing

import dev.terncode.testing.session.CommitSuite
import dev.terncode.testing.session.EnvironmentFactory
import dev.terncode.testing.session.EnvironmentSuite
import dev.terncode.testing.session.LoneCommitSuite
import dev.terncode.testing.session.LoneSessionEndSuite
import dev.terncode.testing.session.LoneSessionFactory
import dev.terncode.testing.session.LoneSessionSuite
import dev.terncode.testing.session.LookUpPagesSuite
import dev.terncode.testing.session.NeverDecodesSuite
import dev.terncode.testing.session.SessionEndSuite
import dev.terncode.testing.session.SessionSuite
import dev.terncode.testing.session.SlowLookUpSuite
import dev.terncode.testing.session.StoreRetrySuite
import dev.terncode.testing.suite.DecoderSuite
import kotlin.reflect.KClass
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfSystemProperty

private var environment = EnvironmentFactory { error("no environment") }
private var lone = LoneSessionFactory { _, _, _ -> error("no session") }
private var core: () -> CoreUnderTest = { error("no core") }

/** The session and decoder suites against toys that are right and toys that are wrong, one mistake each. */
// The slow tier (tasks/README.md): runs only with `-Pslow`.
@EnabledIfSystemProperty(named = "tern.slow", matches = "true")
class SessionSelfTest {
    internal class Sessions : SessionSuite({ ports -> environment.start(ports) })

    internal class Ends : SessionEndSuite({ ports -> environment.start(ports) })

    internal class Environments : EnvironmentSuite({ ports -> environment.start(ports) })

    internal class Commits : CommitSuite({ ports -> environment.start(ports) })

    internal class Pages : LookUpPagesSuite({ ports -> environment.start(ports) })

    internal class SlowLookUps : SlowLookUpSuite({ ports -> environment.start(ports) })

    internal class StoreRetries : StoreRetrySuite({ ports -> environment.start(ports) })

    internal class NeverDecodes : NeverDecodesSuite({ ports -> environment.start(ports) })

    internal class LoneSessions : LoneSessionSuite({ ports, id, watcher -> lone.open(ports, id, watcher) })

    internal class LoneEnds : LoneSessionEndSuite({ ports, id, watcher -> lone.open(ports, id, watcher) })

    internal class LoneCommits : LoneCommitSuite({ ports, id, watcher -> lone.open(ports, id, watcher) })

    internal class Decoders : DecoderSuite({ core() })

    private val older = listOf(Ends::class, Environments::class, Sessions::class)
    private val byRule = mapOf(
        "008.10" to Commits::class, "011.1" to Pages::class, "011.3" to SlowLookUps::class, "011.8" to StoreRetries::class, "011.15" to NeverDecodes::class,
    )
    private val third = byRule.values.toList()
    private val loneSuites = listOf(LoneEnds::class, LoneCommits::class, LoneSessions::class)

    private fun checkPasses(suites: List<KClass<*>>) {
        val failures = suites.flatMap { suite -> run(suite).also { report("Toy", suite, it) }.failures.entries }
        assertTrue(failures.isEmpty(), failures.joinToString("\n") { "${it.key}: ${it.value.message}" })
    }

    /** Prints where a wrong toy fails; true if it fails. */
    private fun fails(name: String, suites: List<KClass<*>>): Boolean {
        val outcomes = suites.associateWith { run(it) }.filterValues { it.failures.isNotEmpty() }
        println("$name: ${outcomes.entries.joinToString { (suite, outcome) -> "${suite.simpleName} ${outcome.failures.size} of ${outcome.passed + outcome.failures.size}" }}")
        outcomes.values.firstNotNullOfOrNull { it.failures.entries.firstOrNull() }?.let { println("    ${it.key}: ${it.value.message.orEmpty().take(160)}") }
        return outcomes.isNotEmpty()
    }

    private fun use(fault: EnvironmentFault?) {
        environment = EnvironmentFactory { ToyEnvironment(it, fault) }
        lone = LoneSessionFactory { ports, id, watcher -> ToyLone(ToyEnvironment(ports, fault), id, watcher) }
    }

    @Test
    fun `the session suites can be passed`() {
        use(null)
        checkPasses(older + third + loneSuites)
    }

    private fun checkFails(faults: List<EnvironmentFault>, suites: List<KClass<*>>) {
        val passed = faults.filterNot { use(it); fails("${it.rule} $it", suites) }
        assertTrue(passed.isEmpty(), "these pass: $passed")
    }

    @Test
    fun `the session suites fail every faulty toy`() = checkFails(EnvironmentFault.entries.filter { it.rule == "008" }, older)

    @Test
    fun `the suites of decision 011 fail every faulty toy`() {
        for ((rule, suite) in byRule) checkFails(EnvironmentFault.entries.filter { it.rule == rule }, listOf(suite))
        val few = EnvironmentFault.entries.groupBy { it.rule }.filterValues { it.size < 3 }.keys
        assertTrue(few.isEmpty(), "fewer than three wrong toys: $few")
    }

    /** What the six faults of T-0104b that only its own tests caught have in common with these. */
    @Test
    fun `the suites of lone sessions fail every faulty toy`() = checkFails(
        listOf(
            EnvironmentFault.LateValue, EnvironmentFault.LateHistory, EnvironmentFault.LateTurnItem, EnvironmentFault.LateCache, EnvironmentFault.LateFailure,
            EnvironmentFault.SavesLate, EnvironmentFault.HalfApplied, EnvironmentFault.SavesPastFailed, EnvironmentFault.ResumesAfterFailed,
        ),
        listOf(LoneEnds::class, LoneCommits::class),
    )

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
    fun `the decoder suite can be passed and fails every faulty toy`() {
        core = { ToyDecoderCore() }
        checkPasses(listOf(Decoders::class))
        val passed = ToyDecoderCore.Fault.entries.filterNot { fault ->
            core = { ToyDecoderCore(fault) }
            fails(fault.name, listOf(Decoders::class))
        }
        assertTrue(passed.isEmpty(), "these pass: $passed")
    }
}
