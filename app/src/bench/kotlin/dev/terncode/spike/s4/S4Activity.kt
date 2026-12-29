package dev.terncode.spike.s4

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.text.LocalBackgroundTextMeasurementExecutor
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * S4 rendering spike, bench build only. Extras choose the scene and variant (see [SpikeArgs] and docs/spikes/S4.md);
 * results are JSON lines under the logcat tag TC_EVIDENCE.
 */
class S4Activity : ComponentActivity() {
    private lateinit var args: SpikeArgs
    private lateinit var report: Report
    private lateinit var recorder: FrameRecorder
    private lateinit var driver: Driver
    private var done = false
    /** Compose's own background text measuring, only for the variant that is about it. */
    private val background by lazy { if (args.variant == "blocks-bg") Executors.newSingleThreadExecutor() else null }

    override fun onCreate(savedInstanceState: Bundle?) {
        args = SpikeArgs(intent)
        val bar = if (args.dark) SystemBarStyle.dark(Color.TRANSPARENT)
        else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        enableEdgeToEdge(bar, bar)
        // Never restore: a run always starts from its intent.
        super.onCreate(null)
        report = Report(this, args)
        if (!args.known) {
            report.error("unknown scene or variant")
            finish()
            return
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        requestHighestRefreshRate()
        recorder = FrameRecorder(window).also { it.start() }
        driver = Driver(args, recorder, report)
        show()
    }

    private fun show() {
        val palette = if (args.dark) DarkPalette else LightPalette
        window.decorView.setBackgroundColor(palette.bgBase)
        val dims = Dims(resources)
        val (code, prose) = args.modes!!
        val env = RenderEnv(
            palette, dims, ComposeStyles(palette), LayoutFactory(resources, palette, dims, code, prose), code, prose,
        )
        if (args.hintUs > 0) recorder.hint = PerfHint.open(this, args.hintUs)
        setContent {
            var content by remember { mutableStateOf<Content?>(null) }
            LaunchedEffect(Unit) {
                val t0 = System.nanoTime()
                val built = buildContent(args, env)
                report.prepareMs = (System.nanoTime() - t0) / 1_000_000
                report.openedAt = System.nanoTime()
                content = built
            }
            content?.let {
                CompositionLocalProvider(LocalBackgroundTextMeasurementExecutor provides background) {
                    SpikeScene(args, env, it) { handle -> run(handle) }
                }
            }
        }
    }

    private suspend fun run(handle: SceneHandle) {
        try {
            driver.drive(handle)
        } catch (e: CancellationException) {
            // Still active means only the scroll was taken over, not the screen closed.
            currentCoroutineContext().ensureActive()
            report.error("a touch interrupted the run")
        } catch (e: Exception) {
            report.error(e.toString())
        }
        done = args.drive != "none"
        if (done && args.finish) finish()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra("go", false) && ::driver.isInitialized) driver.go.complete(Unit)
    }

    override fun onStop() {
        super.onStop()
        if (::recorder.isInitialized && !done && args.drive != "none") {
            report.problem("left the screen during the run")
            report.error("left the screen during the run")
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::recorder.isInitialized) recorder.stop()
    }

    @Suppress("DEPRECATION")
    private fun requestHighestRefreshRate() {
        val display = windowManager.defaultDisplay
        val best = display.supportedModes
            .filter { it.physicalWidth == display.mode.physicalWidth }
            .maxByOrNull { it.refreshRate } ?: return
        window.attributes = window.attributes.apply { preferredDisplayModeId = best.modeId }
    }
}
