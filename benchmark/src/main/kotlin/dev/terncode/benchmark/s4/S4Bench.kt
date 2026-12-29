package dev.terncode.benchmark.s4

import android.app.UiAutomation
import android.content.ComponentName
import android.content.Intent
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.MemoryUsageMetric
import androidx.benchmark.macro.Metric
import androidx.benchmark.macro.TraceSectionMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.uiautomator.Configurator
import org.junit.Rule

private const val PACKAGE = "dev.terncode.android.bench"
private const val ACTIVITY = "dev.terncode.spike.s4.S4Activity"
private const val ITERATIONS = 10
private const val SEED = 1

/**
 * Shared by the S4 benchmarks. Compiled ahead of time in full, as the docs tell the self-driven path to be, so both
 * paths measure the same code. Nothing here looks up nodes, so no accessibility work runs inside the app.
 */
@OptIn(ExperimentalMetricApi::class)
abstract class S4Bench {
    @get:Rule val rule = MacrobenchmarkRule()

    init {
        Configurator.getInstance().uiAutomationFlags = UiAutomation.FLAG_DONT_USE_ACCESSIBILITY
    }

    private fun intent(scene: String, variant: String, run: String) = Intent()
        .setComponent(ComponentName(PACKAGE, ACTIVITY))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        .putExtra("scene", scene).putExtra("variant", variant).putExtra("run", run).putExtra("seed", SEED)

    private fun measure(metrics: List<Metric>, intent: (String) -> Intent, block: MacrobenchmarkScope.(String) -> Unit) {
        var run = ""
        rule.measureRepeated(
            packageName = PACKAGE,
            metrics = metrics,
            compilationMode = CompilationMode.Full(),
            iterations = ITERATIONS,
            setupBlock = {
                run = "mb" + System.nanoTime()
                killProcess()
                pressHome()
                startActivityAndWait(intent(run))
                awaitLine(run, "ready")
            },
        ) { block(run) }
    }

    /** Real swipes over content that has not been on screen before. */
    protected fun scroll(scene: String, variant: String, swipes: Int = 6) = measure(
        metrics = listOf(FrameTimingMetric(), MemoryUsageMetric(MemoryUsageMetric.Mode.Max)),
        intent = { intent(scene, variant, it).putExtra("drive", "none") },
    ) {
        val x = device.displayWidth / 2
        val h = device.displayHeight
        repeat(swipes) {
            device.swipe(x, h * 3 / 4, x, h / 4, 8)
            Thread.sleep(700)
        }
    }

    /** The activity streams 50 KB by itself once told to; only those seconds are inside the measured block. */
    protected fun stream(variant: String) = measure(
        metrics = listOf(
            FrameTimingMetric(),
            MemoryUsageMetric(MemoryUsageMetric.Mode.Max),
            TraceSectionMetric("s4.apply", TraceSectionMetric.Mode.Average),
            TraceSectionMetric("s4.apply", TraceSectionMetric.Mode.Max),
        ),
        intent = {
            intent("stream", variant, it).putExtra("hold", true).putExtra("finish", false)
                .putExtra("passes", 1).putExtra("warmup", 0)
        },
    ) { run ->
        device.executeShellCommand("am start -n $PACKAGE/$ACTIVITY --ez go true")
        awaitLine(run, "summary")
    }

    /** Waits for the activity's own log line, so no fixed sleep decides whether the content was there. */
    private fun MacrobenchmarkScope.awaitLine(run: String, kind: String) {
        val end = System.nanoTime() + 90_000_000_000L
        while (System.nanoTime() < end) {
            val log = device.executeShellCommand("logcat -d -s TC_EVIDENCE:I")
            if (log.lineSequence().any { "\"$run\"" in it && "\"$kind\"" in it }) return
            Thread.sleep(500)
        }
        error("no $kind line for $run")
    }
}
