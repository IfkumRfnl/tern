package dev.terncode.feature.devices

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.SurfaceTexture
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.layout.ContentScale
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.HairlineProgress
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.ListRow
import dev.terncode.design.components.OpensEnd
import dev.terncode.design.components.SectionHeader
import dev.terncode.design.components.Text
import dev.terncode.design.components.TopBar
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.Choice
import dev.terncode.design.page.Page
import dev.terncode.design.page.PageWords
import dev.terncode.design.page.ask
import dev.terncode.design.page.choose
import dev.terncode.design.page.confirm
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type

/** Simulators and emulators of the machine: those of this thread, then the others. */
@Composable
fun DevicesPage(theme: Theme, model: DevicesModel, overlays: Overlays, onOpen: (Device) -> Unit, onBack: () -> Unit) {
    val s = model.state
    Page(theme, "Devices", onBack, busy = s == null && model.trouble.isEmpty() || model.busy.isNotEmpty()) {
        if (model.trouble.isNotEmpty()) item("trouble") { PageWords(theme, model.trouble, bad = true) }
        if (s == null) return@Page
        if (!s.isOn) item("off") {
            Column {
                PageWords(theme, "Devices are off on ${model.calls.name}. Switched on, T3 installs its device tools there when they are first used.")
                Button(theme, "Switch on", Modifier.padding(horizontal = 16.dp).fillMaxWidth(), ButtonKind.Primary, enabled = model.busy.isEmpty()) { model.enable() }
            }
        }
        val mine = s.open.filter { it.first == model.threadId }.mapTo(HashSet()) { it.second }
        val here = s.devices.filter { it.key in mine }
        if (here.isNotEmpty()) item("here") { SectionHeader(theme, "Of this thread") }
        items(here, { "h" + it.key }) { d ->
            ListRow(theme, d.name, icon = Icons.Phone, sub = about(d), onClick = { onOpen(d) }) {
                IconButton(theme, Icons.More, "More") {
                    overlays.choose(d.name, listOf(Choice(false, "Close it here", "The device goes on", Icons.Close), Choice(true, "Shut it down", "For every thread", Icons.Stop))) { if (it) model.shutDown(d) else model.close(d) }
                }
            }
        }
        val others = s.devices.filter { it.key !in mine }.sortedWith(compareBy({ !it.booted }, { it.ios }, { it.name }))
        for ((host, all) in others.groupBy { it.host }) {
            item("host$host") { SectionHeader(theme, all.first().hostName.ifEmpty { "Devices" }) }
            items(all, { "o" + it.key }) { d ->
                val starts = d.key in s.booting || model.busy == d.key
                ListRow(theme, d.name, icon = Icons.Phone, sub = listOf(about(d), if (starts) "Starting…" else if (d.booted) "Runs" else "").filter { it.isNotEmpty() }.joinToString(" · "), onClick = {
                    if (model.busy.isNotEmpty()) return@ListRow
                    if (model.threadId.isEmpty()) onOpen(d)
                    else if (d.booted) model.open(d) { onOpen(d) }
                    else overlays.confirm("Start ${d.name}?", "It starts on ${d.hostName.ifEmpty { model.calls.name }} and belongs to this thread; its agent can use it.", "Start", danger = false) { model.open(d) { onOpen(d) } }
                }) { OpensEnd(theme) }
            }
        }
        for (h in s.hosts) if (h.status == "failed" || h.detail.isNotEmpty() || h.why.isNotEmpty()) item("w" + h.id) {
            Column {
                PageWords(theme, "${h.name}: " + (listOf(h.detail).filter { it.isNotEmpty() } + h.why).joinToString(" ").ifEmpty { h.status }, bad = h.status == "failed")
                if (s.retries && h.status == "failed") Button(theme, "Try ${h.name} again", Modifier.padding(horizontal = 16.dp), small = true) { model.retry(h.id) }
            }
        }
        if (s.isOn && s.devices.isEmpty() && model.busy.isEmpty()) item("none") { PageWords(theme, "No simulator or emulator was found on ${model.calls.name}.") }
    }
}

private fun about(d: Device) = listOf(if (d.ios) "iOS" else "Android", d.version, if (d.physical) "a real one" else "").filter { it.isNotEmpty() }.joinToString(" ")

@Composable
fun DevicePage(theme: Theme, stream: DeviceStream, overlays: Overlays, front: Boolean, onShutDown: () -> Unit, onBack: () -> Unit) {
    val d = stream.device
    Column(Modifier.fillMaxSize().surface(theme.bg.base).windowInsetsPadding(WindowInsets.statusBars).windowInsetsPadding(WindowInsets.navigationBars)) {
        TopBar(theme, d.name, onBack = onBack, end = {
            IconButton(theme, Icons.More, "More") {
                val all = buildList<Choice<() -> Unit>> {
                    if (!d.ios) {
                        add(Choice({ overlays.ask("Type on the device", "Text", "Type", about = "It goes where the cursor is on the device.") { stream.type(it) } }, "Type text", icon = Icons.Compose))
                        add(Choice({ stream.key(66) }, "Enter", icon = Icons.Check))
                        add(Choice({ stream.key(67) }, "Delete a character", icon = Icons.Close))
                    }
                    add(Choice({ stream.power() }, if (d.ios) "Lock" else "Power", icon = Icons.Bolt))
                    if (d.ios) add(Choice({ stream.rotate() }, "Turn it", icon = Icons.Refresh))
                    add(Choice({ stream.again() }, "Connect again", icon = Icons.Refresh))
                    add(Choice({ overlays.confirm("Shut ${d.name} down?", "It ends for every thread that uses it.", "Shut down") { onShutDown() } }, "Shut it down", icon = Icons.Stop))
                }
                overlays.choose(d.name, all, find = false) { it() }
            }
        })
        HairlineProgress(theme, !stream.isLive && !stream.isOver)
        Box(Modifier.weight(1f).fillMaxWidth().padding(8.dp), Alignment.Center) {
            Box(Modifier.aspectRatio(stream.aspect)) {
                if (front) AndroidView({ ScreenView(it, stream) }, Modifier.fillMaxSize(), onRelease = { it.end() }) { it.turn(stream.turned) }
                stream.still?.let { if (!stream.isLive) Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds) }
            }
            if (!stream.isLive && stream.still == null || stream.isOver) Column(Modifier.padding(20.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
                Text(stream.words, Type.bodyM, theme.text.secondary)
                if (stream.isOver) Button(theme, "Connect again", kind = ButtonKind.Primary) { stream.again() }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            // As T3 says it. Buttons that do nothing are not shown.
            if (stream.isLive && !stream.hasInput) return@Row Box(Modifier.fillMaxWidth().height(48.dp), Alignment.Center) { Text("Controls are reconnecting…", Type.labelL, theme.text.secondary) }
            val color = if (stream.hasInput) theme.text.primary else theme.text.tertiary
            if (!d.ios) IconButton(theme, Icons.Back, "Back on the device", size = 22.dp, color = color) { stream.back() }
            IconButton(theme, Icons.Dot, "Home on the device", size = 22.dp, color = color) { stream.home() }
            IconButton(theme, Icons.Stack, "Apps on the device", size = 22.dp, color = color) { stream.recents() }
        }
    }
    LaunchedEffect(front) { if (!front) stream.hide() }
    DisposableEffect(stream) { onDispose { stream.hide() } }
}

/** The screen. Its raw picture may lie on its side: it is turned here. */
@SuppressLint("ViewConstructor")
private class ScreenView(context: Context, private val stream: DeviceStream) : TextureView(context), TextureView.SurfaceTextureListener {
    private var surface: Surface? = null
    private var degrees = 0f
    private var finger = -1

    init {
        surfaceTextureListener = this
        isOpaque = true
        contentDescription = "Screen of ${stream.device.name}"
    }

    fun turn(to: Float) {
        if (to == degrees) return
        degrees = to
        place()
    }

    private fun place() {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0 || h <= 0) return
        setTransform(android.graphics.Matrix().apply {
            postRotate(degrees, w / 2, h / 2)
            if (degrees == 90f || degrees == -90f) postScale(w / h, h / w, w / 2, h / 2)
        })
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        surface = Surface(texture).also(stream::show)
        place()
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = place()

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        end()
        return true
    }

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit

    fun end() {
        stream.hide()
        surface?.release()
        surface = null
    }

    /** One finger. */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        fun tell(phase: Phase, i: Int) = stream.touch(phase, (e.getX(i) / width).coerceIn(0f, 1f), (e.getY(i) / height).coerceIn(0f, 1f))
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                finger = e.getPointerId(0)
                tell(Phase.Begin, 0)
            }
            MotionEvent.ACTION_MOVE -> e.findPointerIndex(finger).let { if (it >= 0) tell(Phase.Move, it) }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                e.findPointerIndex(finger).let { if (it >= 0) tell(Phase.End, it) }
                finger = -1
            }
            MotionEvent.ACTION_POINTER_UP -> if (e.getPointerId(e.actionIndex) == finger) {
                tell(Phase.End, e.actionIndex)
                finger = -1
            }
        }
        return true
    }
}
