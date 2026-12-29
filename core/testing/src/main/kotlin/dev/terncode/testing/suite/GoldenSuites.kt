package dev.terncode.testing.suite

import dev.terncode.testing.CoreUnderTest
import dev.terncode.testing.golden.Golden
import dev.terncode.testing.golden.Play
import dev.terncode.testing.golden.Step
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory

// Every expected value is what T3's own client at T3_REF does with the same values (tools/oracle).
// A module runs a suite by subclassing it. Each test makes its own core.

/** Generated and hand-written thread sessions. */
abstract class ThreadGoldenSuite(private val core: () -> CoreUnderTest) {
    @TestFactory
    fun sessions(): List<DynamicTest> = goldenTests("thread", core) { golden -> golden.steps.none { it is Step.Work } }
}

/** Generated and hand-written shell sessions. */
abstract class ShellGoldenSuite(private val core: () -> CoreUnderTest) {
    @TestFactory
    fun sessions(): List<DynamicTest> = goldenTests("shell", core) { true }
}

/** Recordings of a real server: threads, their history pages and the shell. */
abstract class RecordedSuite(private val core: () -> CoreUnderTest) {
    @TestFactory
    fun sessions(): List<DynamicTest> = goldenTests("recorded", core) { true }
}

/** Pages of collapsed work. Needs [dev.terncode.testing.WorkPagesUnderTest]. */
abstract class WorkPageSuite(private val core: () -> CoreUnderTest) {
    @TestFactory
    fun sessions(): List<DynamicTest> = goldenTests("thread", core) { golden -> golden.steps.any { it is Step.Work } }
}

private fun goldenTests(kind: String, core: () -> CoreUnderTest, wanted: (Golden) -> Boolean): List<DynamicTest> =
    Golden.all(kind).filter(wanted).map { golden -> DynamicTest.dynamicTest(golden.name) { Play.golden(core(), golden) } }
