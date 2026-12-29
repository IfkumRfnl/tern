package dev.terncode.testing

import dev.terncode.testing.outbox.OutboxChangesSuite
import dev.terncode.testing.outbox.OutboxDamagedRowSuite
import dev.terncode.testing.outbox.OutboxErrorSuite
import dev.terncode.testing.outbox.OutboxFactory
import dev.terncode.testing.outbox.OutboxLookUpSuite
import dev.terncode.testing.outbox.OutboxRequestSuite
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private var outbox: OutboxFactory = OutboxFactory { error("no outbox") }

/** The suites of decision 008 against a toy that keeps it and against toys that break it, one rule each. */
class OutboxSelfTest {
    internal class LookUps : OutboxLookUpSuite({ ports -> outbox.start(ports) })

    internal class Errors : OutboxErrorSuite({ ports -> outbox.start(ports) })

    internal class Requests : OutboxRequestSuite({ ports -> outbox.start(ports) })

    internal class DamagedRows : OutboxDamagedRowSuite({ ports -> outbox.start(ports) })

    internal class Changes : OutboxChangesSuite({ ports -> outbox.start(ports) })

    private val named = listOf(LookUps::class, Errors::class, Requests::class, DamagedRows::class, Changes::class)

    @Test
    fun `the suites can be passed`() {
        outbox = OutboxFactory { ToyOutbox(it) }
        val failures = named.flatMap { suite -> run(suite).also { report("ToyOutbox", suite, it) }.failures.entries }
        assertTrue(failures.isEmpty(), failures.joinToString("\n") { "${it.key}: ${it.value.message}" })
    }

    @Test
    fun `the suites fail every faulty toy`() {
        val passed = ArrayList<String>()
        for (fault in OutboxFault.entries - OutboxFault.FIRST_ROUND.toSet()) {
            outbox = OutboxFactory { ToyOutbox(it, fault) }
            val all = named.associateWith { run(it) }.filterValues { it.failures.isNotEmpty() }
            println("$fault: ${all.entries.joinToString { (suite, outcome) -> "${suite.simpleName} ${outcome.failures.size} of ${outcome.passed + outcome.failures.size}" }}")
            all.values.firstNotNullOfOrNull { it.failures.entries.firstOrNull() }?.let { println("    ${it.key}: ${it.value.message.orEmpty().take(160)}") }
            if (all.isEmpty()) passed += fault.name
        }
        assertTrue(passed.isEmpty(), "these pass: $passed")
    }
}
