package dev.terncode.design.overlay

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import dev.terncode.design.tokens.DarkTheme
import dev.terncode.design.tokens.Theme

/**
 * Sheets, menus and toasts of one window, drawn in that window by [OverlayHost]. One back is one layer: opening a menu
 * from a sheet adds a layer, a layer that is on its way out no longer counts. Main thread only.
 */
@Stable
class Overlays internal constructor(internal val scope: CoroutineScope) {
    internal val layers = mutableStateListOf<Layer>()

    /** Of the window, for sheets that are opened from outside a composition. */
    var theme: Theme by mutableStateOf(DarkTheme)
        internal set
    internal var toast by mutableStateOf<ToastState?>(null)
        private set

    /** Height in pixels of what is docked at the bottom of the screen; toasts stand above it. Zero means none. */
    var dockHeight by mutableIntStateOf(0)

    /** The layer that back and taps go to. */
    internal val top: Layer? get() = layers.lastOrNull { !it.closing && !it.hidden }
    val isOpen: Boolean get() = top != null

    /** Another screen comes from outside, a notification or a link: what is open here belongs to the one before it. */
    fun closeAll() = layers.filter { !it.closing && !it.hidden }.asReversed().forEach { it.close() }

    /** Two rests (half and full) with [full]; mark the half part with [sheetHalf]. */
    fun openSheet(
        label: String,
        full: Boolean = false,
        onClosed: () -> Unit = {},
        cover: Boolean = false,
        content: @Composable (SheetState) -> Unit,
    ): SheetState = SheetState(label, full || cover, this, onClosed, content, cover = cover).also {
        layers += it
        it.open()
    }

    /**
     * Composes a sheet out of sight, one part per frame (see [SheetState.reached]), so that [SheetState.show] only has to
     * move it: opening composes and measures nothing. It is kept after it was closed, until [SheetState.discard].
     * [halfHint] is how high the half part will be, for a tap that comes before it was measured.
     */
    fun prepareSheet(
        label: String,
        full: Boolean = false,
        halfHint: Dp = 0.dp,
        onClosed: () -> Unit = {},
        content: @Composable (SheetState) -> Unit,
    ): SheetState = SheetState(label, full, this, onClosed, content, halfHint, kept = true).also {
        layers += it
        it.prepare()
    }

    fun openMenu(
        anchor: Rect,
        items: List<MenuItem>,
        place: MenuPlace = MenuPlace(),
        onClosed: () -> Unit = {},
    ): MenuState = MenuState(anchor, items, place, this, onClosed).also {
        layers += it
        it.open()
    }

    /** Replaces the toast on screen. Gone after 2.2 s, or 5 s when it has something to press. */
    /** Work that a sheet began and that goes on when it is closed; it ends with the window. */
    fun launch(work: suspend () -> Unit) {
        scope.launch { work() }
    }

    fun toast(text: String, vararg actions: ToastAction) {
        toast?.cancel()
        toast = ToastState(text, actions.asList(), this).also { it.open() }
    }

    /** As [toast], but not in the place of one that is on screen: waits for it, and returns when its own has gone. */
    suspend fun say(text: String) {
        snapshotFlow { toast }.first { it == null }
        toast(text)
        val mine = toast
        snapshotFlow { toast }.first { it !== mine }
    }

    internal fun remove(layer: Layer) {
        layers -= layer
    }

    internal fun clearToast(state: ToastState) {
        if (toast === state) toast = null
    }
}

@Composable
fun rememberOverlays(): Overlays {
    val scope = rememberCoroutineScope()
    return remember(scope) { Overlays(scope) }
}

@Stable
abstract class Layer internal constructor() {
    internal var closing by mutableStateOf(false)

    /** Composed, but not there yet. */
    internal open val hidden: Boolean get() = false

    /** Closes from wherever it is. Nothing waits for the animation. */
    abstract fun close()

    /** Predictive back: 0 to 1 while the finger moves. */
    internal open fun backMoved(progress: Float) = Unit
    internal open fun backCancelled() = Unit
}
