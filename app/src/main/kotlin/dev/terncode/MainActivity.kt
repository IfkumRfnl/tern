package dev.terncode

import android.annotation.SuppressLint
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.os.StrictMode
import android.view.Choreographer
import android.view.KeyEvent
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.core.view.WindowCompat
import dev.terncode.design.tokens.AccentChoice
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.ThemeMode
import dev.terncode.design.traceSection
import dev.terncode.feature.inbox.InboxStart
import dev.terncode.feature.settings.Prefs
import dev.terncode.live.Arrivals
import dev.terncode.live.Evidence
import dev.terncode.nav.Destination
import dev.terncode.shell.AppModel
import dev.terncode.shell.Shell
import dev.terncode.shell.key

class MainActivity : ComponentActivity() {
    private var model by mutableStateOf<AppModel?>(null)

    /** What was on the stack, until the model has it. */
    private var saved: ArrayList<String>? = null
    private var barsFor: Theme? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        AppModel.wanted()
        val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        bars(InboxStart.themeMode(intent).resolve(night))
        super.onCreate(savedInstanceState)
        if (packageName.endsWith(".bench") && intent.getBooleanExtra("strict", false)) strict()
        // Nothing here is for a password manager, least of all a pairing code.
        window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        requestHighestRefreshRate()
        saved = savedInstanceState?.getStringArrayList(STACK)
        setContent { Root() }
    }

    /**
     * After `onResume` and right before the window's views, so before the first composition: until then the thread that
     * makes the model (`TernApp`) has the time, and what it has not done by now is all the main thread waits for. Not
     * inside the composition: that could not read state another thread has made since it began.
     */
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (model != null) return
        val m = traceSection("tern model") { AppModel.of(intent, PATIENCE) }
        // A cache that takes longer than that is not waited for: the window stands, and the model comes into it.
        if (m == null) Thread({ AppModel.of(intent, Long.MAX_VALUE)?.let { runOnUiThread { take(it) } } }, "tern-model").start() else take(m)
    }

    private fun take(m: AppModel) {
        if (isDestroyed || model != null) return
        saved?.let { m.stack.restore(it.mapNotNull(Destination::decode)) }
        val isNew = saved == null
        saved = null
        model = m
        if (isNew) arrive(m, intent)
        // Before its first frame: the window is in the theme that the user chose.
        m.phone?.backend?.prefs?.prefs?.value?.let { p ->
            val mode = p.theme.takeIf { it != ThemeMode.System } ?: InboxStart.themeMode(intent)
            bars(mode.resolve(resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES, p.accent))
        }
        InboxStart.attach(this, m.inbox) { m.ledger.loaded }
        afterDrawn {
            Evidence.note("drawn")
            m.phone?.start()
        }
    }

    /** When the first frame with the inbox is on its way to the screen and the next one has begun. */
    private fun afterDrawn(work: () -> Unit) {
        val frames = Choreographer.getInstance()
        frames.postFrameCallback { frames.postFrameCallback { window.decorView.post(work) } }
    }

    /** For the evidence of a journey only (`--ez strict true`): what the main thread reads, writes or asks the network for is logged. */
    private fun strict() = StrictMode.setThreadPolicy(StrictMode.ThreadPolicy.Builder().detectDiskReads().detectDiskWrites().detectNetwork().detectCustomSlowCalls().penaltyLog().build())

    @Composable
    private fun Root() {
        val prefs = model?.phone?.backend?.prefs?.prefs?.collectAsState()?.value
        val theme = (prefs?.theme?.takeIf { it != ThemeMode.System } ?: InboxStart.themeMode(intent)).resolve(isSystemInDarkTheme(), prefs?.accent ?: AccentChoice.Blue)
        LaunchedEffect(theme) {
            bars(theme)
            window.decorView.post(::inkBars)
        }
        InboxStart.Scaled(intent) {
            model?.let { m -> Sized(prefs) { Shell(theme, m) { onBackPressedDispatcher.onBackPressed() } } }
        }
    }

    /** Display and text size, on top of the phone's own. */
    @Composable
    private fun Sized(prefs: Prefs?, content: @Composable () -> Unit) {
        val here = LocalDensity.current
        val display = prefs?.display?.scale ?: 1f
        val text = prefs?.text?.scale ?: 1f
        val density = if (display == 1f && text == 1f) here else Density(here.density * display, here.fontScale * text)
        CompositionLocalProvider(LocalDensity provides density, content = content)
    }

    private fun bars(theme: Theme) {
        if (barsFor === theme) return
        barsFor = theme
        val bar = if (theme.dark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        enableEdgeToEdge(bar, bar)
        window.decorView.setBackgroundColor(theme.bg.base.toArgb())
    }

    /** The phone may go dark or light while the app is away or open: its bars then keep the ink they had, unless told anew. */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) inkBars()
    }

    private fun inkBars() {
        val isLight = !(barsFor ?: return).dark
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        // The same word twice is not passed on.
        for (light in booleanArrayOf(!isLight, isLight)) {
            bars.isAppearanceLightStatusBars = light
            bars.isAppearanceLightNavigationBars = light
        }
    }

    /** The app's own keys, before any field has them. A keyboard on the screen has none. */
    // Activity's public callback requires forwarding unhandled keys. AndroidX restricts its intermediate override.
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val m = model
        if (m != null && event.isCtrlPressed && event.device?.isVirtual == false && m.key(event) { onBackPressedDispatcher.onBackPressed() }) return true
        return super.dispatchKeyEvent(event)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        InboxStart.told(intent)
        setIntent(intent)
        model?.let { arrive(it, intent) }
    }

    /** Shared from another app, a link, a shortcut, the widget. */
    private fun arrive(m: AppModel, intent: Intent) {
        val backend = m.phone?.backend ?: return
        val to = Arrivals.take(this, intent, backend) { backend.notice(it) } ?: return
        if (m.stack.top.value == to) return
        m.overlays?.closeAll()
        m.stack.push(to)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val above = model?.stack?.staying?.drop(1)?.mapTo(ArrayList()) { it.value.encode() } ?: saved ?: return
        outState.putStringArrayList(STACK, above)
    }

    /** Some vendor skins hold apps at 60 Hz unless they ask (plan 2.1). */
    @Suppress("DEPRECATION")
    private fun requestHighestRefreshRate() {
        val display = windowManager.defaultDisplay
        val best = display.supportedModes
            .filter { it.physicalWidth == display.mode.physicalWidth }
            .maxByOrNull { it.refreshRate } ?: return
        window.attributes = window.attributes.apply { preferredDisplayModeId = best.modeId }
    }

    private companion object {
        const val STACK = "stack"

        /** Longer than the cache has ever taken; far from what Android calls not responding. */
        const val PATIENCE = 400L
    }
}
