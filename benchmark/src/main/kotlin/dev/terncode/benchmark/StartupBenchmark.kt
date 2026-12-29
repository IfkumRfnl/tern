package dev.terncode.benchmark

import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StartupBenchmark {
    @get:Rule val rule = MacrobenchmarkRule()

    @Test fun cold() = run(StartupMode.COLD)
    @Test fun warm() = run(StartupMode.WARM)
    @Test fun hot() = run(StartupMode.HOT)

    private fun run(mode: StartupMode) = rule.measureRepeated(
        packageName = "dev.terncode.android.bench",
        metrics = listOf(StartupTimingMetric()),
        compilationMode = CompilationMode.Partial(),
        iterations = 15,
        startupMode = mode,
        setupBlock = { pressHome() },
    ) { startActivityAndWait() }
}
