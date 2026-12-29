package dev.terncode.testing

import dev.terncode.testing.outbox.OutboxChangesSuite
import dev.terncode.testing.outbox.OutboxCreateSuite
import dev.terncode.testing.outbox.OutboxDamagedRowSuite
import dev.terncode.testing.outbox.OutboxErrorSuite
import dev.terncode.testing.outbox.OutboxFactory
import dev.terncode.testing.outbox.OutboxFailedLookUpSuite
import dev.terncode.testing.outbox.OutboxFaultSuite
import dev.terncode.testing.outbox.OutboxLookUpSuite
import dev.terncode.testing.outbox.OutboxRefusalSuite
import dev.terncode.testing.outbox.OutboxRejectedSuite
import dev.terncode.testing.outbox.OutboxRequestSuite
import dev.terncode.testing.outbox.OutboxRulesSuite
import dev.terncode.testing.outbox.OutboxSendAgainSuite
import dev.terncode.testing.outbox.OutboxSizeSuite
import dev.terncode.testing.outbox.OutboxTimeSuite
import dev.terncode.testing.outbox.OutboxUserSuite
import dev.terncode.testing.outbox.OutboxWindowSuite
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfSystemProperty

private var outbox: OutboxFactory = OutboxFactory { error("no outbox") }

/** The suites of decision 011 against a toy that keeps it and against toys that break it, one rule each. */
// The slow tier (tasks/README.md): runs only with `-Pslow`.
@EnabledIfSystemProperty(named = "tern.slow", matches = "true")
class ThirdOutboxSelfTest {
    internal class Windows : OutboxWindowSuite({ ports -> outbox.start(ports) })

    internal class Refusals : OutboxRefusalSuite({ ports -> outbox.start(ports) })

    internal class SendAgain : OutboxSendAgainSuite({ ports -> outbox.start(ports) })

    internal class Rejections : OutboxRejectedSuite({ ports -> outbox.start(ports) })

    internal class FailedLookUps : OutboxFailedLookUpSuite({ ports -> outbox.start(ports) })

    internal class Sizes : OutboxSizeSuite({ ports -> outbox.start(ports) })

    internal class Times : OutboxTimeSuite({ ports -> outbox.start(ports) })

    internal class Creates : OutboxCreateSuite({ ports -> outbox.start(ports) })

    internal class Faults : OutboxFaultSuite({ ports -> outbox.start(ports) })

    internal class Rules : OutboxRulesSuite({ ports -> outbox.start(ports) })

    internal class Users : OutboxUserSuite({ ports -> outbox.start(ports) })

    internal class LookUps : OutboxLookUpSuite({ ports -> outbox.start(ports) })

    internal class Errors : OutboxErrorSuite({ ports -> outbox.start(ports) })

    internal class Requests : OutboxRequestSuite({ ports -> outbox.start(ports) })

    internal class DamagedRows : OutboxDamagedRowSuite({ ports -> outbox.start(ports) })

    internal class Changes : OutboxChangesSuite({ ports -> outbox.start(ports) })

    private val named = listOf(Windows::class, SendAgain::class, Refusals::class, Rejections::class, FailedLookUps::class, Sizes::class, Times::class, Creates::class)
    private val older = listOf(Rules::class, Users::class, LookUps::class, Errors::class, Requests::class, DamagedRows::class, Changes::class)

    private fun check(suites: List<kotlin.reflect.KClass<*>>) {
        outbox = OutboxFactory { ThirdToyOutbox(it) }
        val failures = suites.flatMap { suite -> run(suite).also { report("ThirdToyOutbox", suite, it) }.failures.entries }
        assertTrue(failures.isEmpty(), failures.joinToString("\n") { "${it.key}: ${it.value.message}" })
    }

    @Test
    fun `the suites can be passed`() = check(named + Faults::class)

    /** Decision 011 takes nothing back but the moment at which something is called not delivered. */
    @Test
    fun `what keeps decision 011 passes the older suites`() = check(older)

    @Test
    fun `the suites fail every faulty toy`() {
        val passed = ArrayList<String>()
        for (fault in ThirdFault.entries) {
            outbox = OutboxFactory { ThirdToyOutbox(it, fault) }
            val outcomes = named.associateWith { run(it) }.filterValues { it.failures.isNotEmpty() }
            val all = outcomes.ifEmpty { mapOf(Faults::class to run(Faults::class)) }
            println("${fault.rule} $fault: ${all.entries.joinToString { (suite, outcome) -> "${suite.simpleName} ${outcome.failures.size} of ${outcome.passed + outcome.failures.size}" }}")
            all.values.firstNotNullOfOrNull { it.failures.entries.firstOrNull() }?.let { println("    ${it.key}: ${it.value.message.orEmpty().lineSequence().joinToString(" ").take(200)}") }
            if (all.values.all { it.failures.isEmpty() }) passed += fault.name
        }
        assertTrue(passed.isEmpty(), "these pass: $passed")
        val few = ThirdFault.entries.groupBy { it.rule }.filterValues { it.size < 3 }.keys
        assertTrue(few.isEmpty(), "fewer than three wrong toys: $few")
    }
}
