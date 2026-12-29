package dev.terncode.feature.thread.lab

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.overlay.OverlayHost
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.overlay.rememberOverlays
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.ThemeMode
import dev.terncode.design.tokens.Type
import dev.terncode.feature.thread.ThreadHost
import dev.terncode.feature.thread.ThreadModel
import dev.terncode.feature.thread.ThreadScreen
import dev.terncode.feature.thread.ThreadStart
import dev.terncode.feature.thread.fake.FakeTexts
import dev.terncode.feature.thread.fake.FakeThreadSource
import dev.terncode.feature.thread.view.AttachmentMark
import dev.terncode.feature.thread.view.Outgoing
import dev.terncode.feature.thread.view.SendLine
import dev.terncode.feature.thread.view.SendMark
import dev.terncode.feature.thread.view.SendTone
import dev.terncode.feature.thread.view.WorkspaceTool
import dev.terncode.markdown.Target

/**
 * The thread screen alone, for the phone session. Bench build only. Extras: `--es thread queue|flaky|parser|build|mib|
 * longest|every`, `--ei window N` (500), `--el delay ms` (how long the machine takes), `--es theme dark|light`,
 * `--ef text 2.0`, `--ez fresh true` (no tail kept), `--ez sends true` (messages in every state).
 * On the running lab: `--es report <label>`; `--ez again true` (closes the thread and opens it again: the tail is there);
 * `--ez stream true [--ei hz 20] [--ei bytes 51200] [--ef seconds 25]`; `--ez jump true`.
 */
class ThreadLabActivity : ComponentActivity() {
    private lateinit var probe: Probe
    private var source by mutableStateOf<FakeThreadSource?>(null)
    private var model by mutableStateOf<ThreadModel?>(null)
    private var streams = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        val since = SystemClock.uptimeMillis()
        bars(mode().resolve(resources.configuration.isNightModeActive))
        super.onCreate(null)
        requestHighestRefreshRate()
        probe = Probe(window).also { it.start() }
        if (intent.getBooleanExtra("fresh", false)) FileTails(this, thread()).delete()
        open(since)
        setContent { Root() }
    }

    private fun thread() = intent.getStringExtra("thread") ?: "queue"

    private fun mode() = ThemeMode.entries.first { it.name.equals(intent.getStringExtra("theme") ?: "system", true) }

    private fun open(since: Long) {
        val id = thread()
        val s = ThreadStart.fake(this, id, intent.getLongExtra("delay", 0), intent.getIntExtra("window", 500))
        val m = ThreadModel(s)
        probe.watch(m)
        m.onShown = { entries, first -> probe.shown(if (first) "first" else "then", id, since, entries) }
        source = s
        model = m
        if (intent.getBooleanExtra("sends", false)) m.setOutgoing(sends)
    }

    @Composable
    private fun Root() {
        val theme = mode().resolve(isSystemInDarkTheme())
        LaunchedEffect(theme) { bars(theme) }
        val scale = intent.getFloatExtra("text", 0f)
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides if (scale == 0f) density else Density(density.density, scale)) {
            val overlays = rememberOverlays()
            val active = remember { mutableStateOf(true) }
            OverlayHost(theme, overlays) {
                val m = model ?: return@OverlayHost
                key(m) {
                    ThreadScreen(theme, m, overlays, remember(m) { Host(overlays) }, active) { modifier, queue, strip ->
                        Dock(theme, modifier, queue, strip)
                    }
                }
            }
        }
    }

    /** Stands where the composer is in the app. */
    @Composable
    private fun Dock(theme: Theme, modifier: Modifier, queue: @Composable () -> Unit, strip: @Composable () -> Unit) {
        Column(modifier.fillMaxWidth().surface(theme.bg.base).navigationBarsPadding().padding(start = 12.dp, end = 12.dp, bottom = 10.dp)) {
            queue()
            strip()
            Column(Modifier.fillMaxWidth().surface(theme.bg.raised, theme.stroke.subtle, Radius.bar).defaultMinSize(minHeight = 88.dp).padding(17.dp, 13.dp)) {
                Text("Message", Type.bodyL, theme.text.tertiary)
            }
        }
    }

    private inner class Host(private val overlays: Overlays) : ThreadHost {
        override fun back() = finish()
        override fun copy(text: String) = overlays.toast("Copied ${text.length} characters")
        override fun share(text: String) = overlays.toast("Shares ${text.length} characters")
        override fun shareThread() = overlays.toast("Shares the thread")
        override fun copyLink() = overlays.toast("Copies a link")
        override fun rename() = overlays.toast("Renames the thread")
        override fun openLink(address: String) = overlays.toast("Opens $address")
        override fun openMention(target: Target) = overlays.toast("Opens ${target.href}")
        override fun openAttachment(file: AttachmentMark) = overlays.toast("Opens ${file.name}")
        override fun open(tool: WorkspaceTool) = overlays.toast("Opens ${tool.name}")
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val m = model ?: return
        intent.getStringExtra("report")?.let { probe.report(it, m) }
        if (intent.getBooleanExtra("again", false)) {
            m.close()
            open(SystemClock.uptimeMillis())
        }
        if (intent.getBooleanExtra("jump", false)) {
            m.jump()
            m.toEnd()
        }
        if (intent.getBooleanExtra("stream", false)) {
            val text = FakeTexts.long(intent.getIntExtra("bytes", 51_200))
            source?.stream("stream-${streams++}", text, intent.getIntExtra("hz", 20), intent.getFloatExtra("seconds", 25f))
        }
    }

    private fun bars(theme: Theme) {
        val bar = if (theme.dark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        enableEdgeToEdge(bar, bar)
        window.decorView.setBackgroundColor(theme.bg.base.toArgb())
    }

    override fun onDestroy() {
        super.onDestroy()
        model?.close()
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

    private companion object {
        val sends = listOf(
            Outgoing("s1", "Great. Please also run the full suite against Node 26.", line = SendLine("Not confirmed, retrying", SendTone.Warning, SendMark.Retrying)),
            Outgoing("s2", "And open a PR when it is green.", line = SendLine("Not delivered", SendTone.Bad, SendMark.Failed, "Retry", edit = true)),
            Outgoing("s3", "This one is on its way.", line = SendLine("Sending")),
        )
    }
}
