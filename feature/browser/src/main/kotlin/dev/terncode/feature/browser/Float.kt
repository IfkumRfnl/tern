// The floating browser player of a thread. Ported from T3 Code, apps/mobile/src/features/browser/ThreadBrowserFloat.tsx
// (and browserTabTitle of browserTabs.ts), at origin/main 2fe9f932 (MIT, see NOTICE). T3 draws the stream in its WebView
// document; here it is the app's own stream view (StreamView), as the full browser page draws it. No WebView.
package dev.terncode.feature.browser

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.Told
import dev.terncode.calls.flag
import dev.terncode.calls.get
import dev.terncode.calls.list
import dev.terncode.calls.text
import dev.terncode.calls.value
import dev.terncode.calls.words
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.tokens.Theme
import java.net.URI
import kotlin.coroutines.CoroutineContext
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A tab the machine's browser streams, and whether an agent asked for it to be shown ([reveal], once per [revealId]). */
data class FloatTab(val tab: Tab, val reveal: Boolean, val revealId: String?) {
    companion object {
        fun of(s: JsonElement) = FloatTab(Tab.of(s), s.flag("reveal"), s["revealRequest"].text("id"))
    }
}

/** The streamed tabs of one thread, as the float needs them: what the list said, then every event. Main thread. */
@Stable
class FloatTabs(private val calls: MachineCalls, private val threadId: String, main: CoroutineContext = Dispatchers.Main.immediate) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + main)
    val tabs = mutableStateListOf<FloatTab>()

    /** The first list came. */
    var isKnown by mutableStateOf(false)
        private set

    init {
        scope.launch {
            calls.follow("subscribePreviewEvents").collect { t ->
                when (t) {
                    Told.Began -> list()
                    is Told.Value -> take(t.value)
                    else -> Unit
                }
            }
        }
        list()
    }

    private fun list() {
        scope.launch {
            val json = calls.ask("preview.list", buildJsonObject { put("threadId", threadId) }).value ?: return@launch
            tabs.clear()
            tabs.addAll(json.list("sessions").map(FloatTab::of).filter { it.tab.streams })
            isKnown = true
        }
    }

    internal fun take(event: JsonElement) {
        if (event.text("threadId") != threadId) return
        val id = event.words("tabId")
        val at = tabs.indexOfFirst { it.tab.id == id }
        when (event.text("type")) {
            "closed" -> if (at >= 0) tabs.removeAt(at)
            "opened", "navigated", "resized" -> event["snapshot"]?.let(FloatTab::of)?.let { t ->
                if (!t.tab.streams) {
                    if (at >= 0) tabs.removeAt(at)
                } else if (at >= 0) tabs[at] = t else tabs.add(t)
            }
            "failed" -> if (at >= 0) tabs[at] = tabs[at].copy(tab = tabs[at].tab.copy(url = event.words("url"), title = event.words("title"), state = "LoadFailed", about = event.words("description")))
        }
    }

    override fun close() = scope.cancel()
}

/**
 * Which tab pops the player. The first list is only remembered: a tab pops when it asks to be shown after it, by a new
 * reveal request, or (on a server without requests) by coming new with its reveal mark. The last such tab wins.
 */
internal class Reveals {
    private var seen: Map<String, String?>? = null

    fun next(tabs: List<FloatTab>): String? {
        val before = seen
        seen = tabs.associate { it.tab.id to it.revealId }
        if (before == null) return null
        return tabs.lastOrNull { t -> t.reveal && if (t.revealId != null) before[t.tab.id] != t.revealId else !before.containsKey(t.tab.id) }?.tab?.id
    }
}

/** T3's browserTabTitle: a new tab, the page's title, or the host it is on. */
internal fun floatTitle(t: Tab): String = when {
    t.state == "Idle" -> "New tab"
    t.title.isNotBlank() -> t.title
    else -> runCatching { URI(t.url).host }.getOrNull()?.ifEmpty { null } ?: t.url
}

private val LONG_SIDE = 184.dp
private val THREAD_BAR = 60.dp

/**
 * Over the thread screen: a small live picture of the tab an agent revealed, under the thread's bar at the end. A tap
 * opens the tab ([onOpen]); the cross puts it away until the next reveal. [front]: the screen and the app are seen; the
 * stream runs only then.
 */
@Composable
fun BrowserFloat(theme: Theme, tabs: FloatTabs, calls: MachineCalls, threadId: String, front: Boolean, onOpen: (String) -> Unit) {
    var shownId by remember(tabs) { mutableStateOf<String?>(null) }
    LaunchedEffect(tabs) {
        val reveals = Reveals()
        snapshotFlow { if (tabs.isKnown) tabs.tabs.toList() else null }.collect { list -> if (list != null) reveals.next(list)?.let { shownId = it } }
    }
    val tab = shownId?.let { id -> tabs.tabs.firstOrNull { it.tab.id == id }?.tab }
    val keyboard = LocalSoftwareKeyboardController.current
    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars).padding(top = THREAD_BAR + 8.dp, end = 12.dp), Alignment.TopEnd) {
        AnimatedVisibility(tab != null && front, enter = fadeIn(tween(180)), exit = fadeOut(tween(120))) {
            // What fades out is the tab that was there.
            val last = remember { mutableStateOf(tab) }
            if (tab != null) last.value = tab
            last.value?.let { t ->
                Player(theme, calls, threadId, t, { shownId = null }) {
                    shownId = null
                    keyboard?.hide()
                    onOpen(t.id)
                }
            }
        }
    }
}

@Composable
private fun Player(theme: Theme, calls: MachineCalls, threadId: String, tab: Tab, onClose: () -> Unit, onOpen: () -> Unit) {
    val model = remember(tab.id) { StreamModel(calls, threadId, tab.id) }
    DisposableEffect(model) { onDispose { model.close() } }
    LaunchedEffect(model.isGone) { if (model.isGone) onClose() }
    var viewport by remember(model) { mutableStateOf<Pair<Float, Float>?>(null) }
    val (w, h) = playerSize(viewport)
    val shape = RoundedCornerShape(16.dp)
    Box(Modifier.size(w, h).shadow(6.dp, shape).clip(shape).surface(theme.bg.raised, theme.stroke.subtle, 16.dp)) {
        AndroidView({ context ->
            StreamView(context, model).also {
                val draw = model.painted
                model.painted = {
                    draw()
                    if (model.width > 0 && model.height > 0) viewport = model.width to model.height
                }
            }
        }, Modifier.fillMaxSize())
        // Above the picture, so no touch reaches the page: the player only opens the tab.
        Box(
            Modifier.fillMaxSize()
                .semantics { contentDescription = "Open browser, ${floatTitle(tab)}" }
                .clickable(onClickLabel = "Opens the browser tab full screen", role = Role.Button, onClick = onOpen),
        )
        // The cross is 24 at 6 from the corner; what takes the touch reaches past it.
        Box(
            Modifier.align(Alignment.TopEnd).size(36.dp)
                .clickable(role = Role.Button, onClick = onClose)
                .semantics { contentDescription = "Close floating preview" },
            Alignment.Center,
        ) {
            Box(Modifier.size(24.dp).clip(CircleShape).surface(Color.Black.copy(alpha = 0.55f), radius = 12.dp), Alignment.Center) { Icon(Icons.Close, Color.White, size = 11.dp) }
        }
    }
}

/** T3's size: the long side is 184, the page's aspect kept between 1:2 and 2:1, 16:10 until the page tells its own. */
internal fun playerSize(viewport: Pair<Float, Float>?): Pair<Dp, Dp> {
    val aspect = (viewport?.let { it.first / it.second } ?: (16f / 10f)).coerceIn(0.5f, 2f)
    val width = if (aspect >= 1f) LONG_SIDE.value else (LONG_SIDE.value * aspect).roundToInt().toFloat()
    return width.dp to (width / aspect).roundToInt().toFloat().dp
}
