package dev.terncode.design.gallery

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import dev.terncode.design.components.surface
import dev.terncode.design.overlay.OverlayHost
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.overlay.rememberOverlays
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.ThemeMode

/**
 * Every component of :design in both themes, bench build only.
 * Extras: page parts|settings|signin|sheet|run, theme system|dark|light, open sheet|menu|toast (on the run page),
 * measure fonts|icons-code|icons-xml. An intent with `--es report <label>` prints the sheet numbers under TC_EVIDENCE.
 */
class GalleryActivity : ComponentActivity() {
    private lateinit var frames: FrameLog
    private lateinit var probe: Probe
    private var mode by mutableStateOf(ThemeMode.System)
    private var page by mutableStateOf("parts")
    private var opens = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        read(intent)
        super.onCreate(null)
        when (val m = intent.getStringExtra("measure")) {
            "icons-code", "icons-xml" -> measureIcons(this, m.removePrefix("icons-"))
            "fonts" -> measureFonts(this)
        }
        requestHighestRefreshRate()
        frames = FrameLog(window).also { it.start() }
        probe = Probe(frames)
        setContent { Root() }
    }

    @Composable
    private fun Root() {
        val theme = mode.resolve(isSystemInDarkTheme())
        val overlays = rememberOverlays()
        LaunchedEffect(theme) { bars(theme) }
        OverlayHost(theme, overlays) {
            Box(Modifier.fillMaxSize().surface(theme.bg.base)) { Page(theme, overlays) }
        }
    }

    @Composable
    private fun Page(theme: Theme, overlays: Overlays) {
        when (page) {
            "settings" -> SettingsPage(theme, mode, { mode = it }, ::finish)
            "signin" -> SignInPage(theme)
            "sheet" -> SheetLab(theme, overlays, probe)
            "run" -> RunPage(theme, overlays, opens)
            else -> PartsPage(theme, overlays, mode, { mode = it }, probe)
        }
    }

    private fun bars(theme: Theme) {
        val bar = if (theme.dark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        enableEdgeToEdge(bar, bar)
        window.decorView.setBackgroundColor(theme.bg.base.toArgb())
    }

    private fun read(i: Intent) {
        mode = when (i.getStringExtra("theme")) {
            "dark" -> ThemeMode.Dark
            "light" -> ThemeMode.Light
            else -> ThemeMode.System
        }
        page = i.getStringExtra("page") ?: "parts"
        opens = i.getStringExtra("open") ?: ""
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra("report")?.let { probe.report(it) }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        probe.touch(ev)
        return super.dispatchTouchEvent(ev)
    }

    override fun onDestroy() {
        super.onDestroy()
        frames.stop()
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
