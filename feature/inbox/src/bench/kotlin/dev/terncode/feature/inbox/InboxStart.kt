package dev.terncode.feature.inbox

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.view.Choreographer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import dev.terncode.design.tokens.ThemeMode
import dev.terncode.feature.inbox.fake.FakeInboxSource
import dev.terncode.feature.inbox.model.InboxSource
import kotlinx.coroutines.MainScope

/**
 * The bench build's inbox: the real one with measurements, and made-up threads for `--ei rows N` (40 with `live` alone) or
 * `--ez live false` (nothing changes by itself). Other extras of the main activity: `--ez strict true` (MainActivity), `--es theme dark|light`,
 * `--ef text 2.0` (text size of this app only, so the phone's own setting stays as it is), and on a running activity
 * `--es report <label>` (numbers so far under TC_EVIDENCE, then a fresh count).
 */
object InboxStart {
    private var probe: InboxProbe? = null

    fun asked(intent: Intent): InboxSource? {
        if (!intent.hasExtra("rows") && !intent.hasExtra("live")) return null
        return FakeInboxSource(MainScope(), intent.getIntExtra("rows", 40), intent.getBooleanExtra("live", true))
    }

    fun warm(context: Context, source: InboxSource) = warmInbox(context, source.state.value)

    fun themeMode(intent: Intent?): ThemeMode = when (intent?.getStringExtra("theme")) {
        "dark" -> ThemeMode.Dark
        "light" -> ThemeMode.Light
        else -> ThemeMode.System
    }

    @Composable
    fun Scaled(intent: Intent?, content: @Composable () -> Unit) {
        val text = intent?.getFloatExtra("text", 0f) ?: 0f
        if (text == 0f) return content()
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, text), content = content)
    }

    /** The probe is made when the start is over: its buffers (640 KB), its thread and its listener are not part of it. */
    fun attach(activity: Activity, model: InboxModel, loaded: () -> List<String>) {
        var atFirst = emptyList<String>()
        Choreographer.getInstance().postFrameCallback { Choreographer.getInstance().postFrameCallback { atFirst = loaded() } }
        Handler(activity.mainLooper).postDelayed({
            if (activity.isDestroyed) return@postDelayed
            probe = InboxProbe(activity, loaded).also { p ->
                p.start(atFirst)
                model.onSearchResults(p::found)
            }
        }, PROBE_MS)
    }

    private const val PROBE_MS = 1500L

    fun told(intent: Intent) {
        intent.getStringExtra("report")?.let { probe?.report(it) }
    }
}
