package dev.terncode.testing

import kotlin.reflect.KClass
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.platform.engine.TestExecutionResult
import org.junit.platform.engine.discovery.DiscoverySelectors.selectClass
import org.junit.platform.engine.discovery.DiscoverySelectors.selectMethod
import org.junit.platform.launcher.TestExecutionListener
import org.junit.platform.launcher.TestIdentifier
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder
import org.junit.platform.launcher.core.LauncherFactory

internal class Outcome(val passed: Int, val failures: Map<String, Throwable>) {
    override fun toString() = "$passed passed, ${failures.size} failed"
}

internal fun run(suite: KClass<*>, methods: List<String> = emptyList()): Outcome {
    var passed = 0
    val failures = LinkedHashMap<String, Throwable>()
    val listener = object : TestExecutionListener {
        override fun executionFinished(id: TestIdentifier, result: TestExecutionResult) {
            if (!id.isTest && result.status == TestExecutionResult.Status.SUCCESSFUL) return
            val parent = id.uniqueIdObject.segments.dropLast(if (id.isTest && "dynamic" in id.uniqueId) 1 else 0).last().value
            if (result.status == TestExecutionResult.Status.SUCCESSFUL) passed++
            else failures["$parent / ${id.displayName}"] = result.throwable.orElseThrow()
        }
    }
    val selectors = if (methods.isEmpty()) listOf(selectClass(suite.java)) else methods.map { selectMethod(suite.java, it) }
    val request = LauncherDiscoveryRequestBuilder.request().selectors(selectors).build()
    LauncherFactory.create().execute(request, listener)
    assertTrue(passed + failures.size > 0, "no tests in $suite")
    return Outcome(passed, failures)
}

internal fun report(who: String, suite: KClass<*>, outcome: Outcome) {
    println("$who, ${suite.simpleName}: $outcome")
    outcome.failures.entries.groupBy { it.key.substringBefore(" / ").removeSuffix("()") }.forEach { (test, all) ->
        println("    ${all.size} x $test: ${all.first().value.message.orEmpty().lineSequence().take(2).joinToString(" ").take(220)}")
    }
}
