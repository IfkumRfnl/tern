package dev.terncode.feature.composer.lab

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import dev.terncode.design.components.surface
import dev.terncode.design.overlay.OverlayHost
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.overlay.rememberOverlays
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.ThemeMode
import dev.terncode.feature.composer.ComposerHost
import dev.terncode.feature.composer.ComposerStart
import dev.terncode.feature.composer.PickKind
import dev.terncode.feature.composer.fake.FakeCatalog
import dev.terncode.feature.composer.fake.FakeComposerSource
import dev.terncode.feature.composer.fake.FakeNet
import dev.terncode.feature.composer.fake.FakeRequests
import dev.terncode.feature.composer.model.ApprovalRequest
import dev.terncode.feature.composer.model.Attachment
import dev.terncode.feature.composer.model.ComposerState
import dev.terncode.feature.composer.model.FollowUp
import dev.terncode.feature.composer.model.OutgoingMessage
import dev.terncode.feature.composer.model.ProviderSwitch
import dev.terncode.feature.composer.model.RunActivity
import dev.terncode.feature.composer.model.ThreadSide
import kotlinx.coroutines.MainScope

/**
 * A thread's composer with made-up data, bench build only. Extras: `--es request <FakeRequests name>`, `--ez running`,
 * `--ez steer`, `--es net good|slow|lost`, `--es switching free|handoff|blocked`, `--ei models N` (more of them),
 * `--es theme dark|light`, `--ef text 2.0`, and on the running activity `--es report <label>` (TC_EVIDENCE).
 */
class ComposerLabActivity : ComponentActivity() {
    private lateinit var probe: TapProbe

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(null)
        requestHighestRefreshRate()
        probe = TapProbe(window).also { it.start() }
        setContent { Root() }
    }

    @Composable
    private fun Root() {
        val theme = mode().resolve(isSystemInDarkTheme())
        LaunchedEffect(theme) { bars(theme) }
        val scale = intent.getFloatExtra("text", 0f)
        val density = LocalDensity.current
        val scaled = if (scale == 0f) density else Density(density.density, scale)
        CompositionLocalProvider(LocalDensity provides scaled) {
            val overlays = rememberOverlays()
            val source = remember { FakeComposerSource(state(), MainScope(), FakeNet.entries.first { it.name.equals(text("net", "good"), true) }) }
            OverlayHost(theme, overlays) {
                Box(Modifier.fillMaxSize().surface(theme.bg.base)) { LabScreen(theme, source, overlays, remember { Host(overlays) }) }
            }
        }
    }

    private fun text(key: String, otherwise: String) = intent.getStringExtra(key) ?: otherwise

    private fun mode() = ThemeMode.entries.first { it.name.equals(text("theme", "system"), true) }

    private fun state() = ComposerState(
        "lab",
        run = FakeCatalog.defaults,
        models = FakeCatalog.models(ProviderSwitch.entries.first { it.name.equals(text("switching", "handoff"), true) }, intent.getIntExtra("models", 0)),
        activity = RunActivity(
            intent.getBooleanExtra("running", false),
            followUp = if (intent.getBooleanExtra("steer", false)) FollowUp.Steer else FollowUp.Queue,
        ),
        suggest = FakeComposerSource.suggest,
        thread = ThreadSide(FakeRequests.named(intent.getStringExtra("request")), machine = "Studio"),
    )

    private inner class Host(private val overlays: Overlays) : ComposerHost {
        override fun pick(kind: PickKind, put: (Attachment) -> Unit) {
            ComposerStart.pick(kind, put)
        }

        override fun sent(message: OutgoingMessage, words: Offset?) = Unit

        override fun openChanges(request: ApprovalRequest) = overlays.toast("Opens the changes")

        override fun copy(text: String) {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Text", text))
        }
    }

    private fun bars(theme: Theme) {
        val bar = if (theme.dark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        enableEdgeToEdge(bar, bar)
        window.decorView.setBackgroundColor(theme.bg.base.toArgb())
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra("report")?.let { probe.report(it) }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        probe.touch(ev)
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        probe.key(event)
        return super.dispatchKeyEvent(event)
    }

    override fun onDestroy() {
        super.onDestroy()
        probe.stop()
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
