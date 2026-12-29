package dev.terncode.design.overlay

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Motion
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** [onClick] gets where the action was, so a menu can open in its place. */
@Immutable
class ToastAction(val text: String, val onClick: (Rect) -> Unit)

@Stable
internal class ToastState(val text: String, val actions: List<ToastAction>, private val owner: Overlays) {
    private val fade = Fade(owner.scope)
    private var timer: Job? = null
    val shown: Float get() = fade.value
    var leaving = false
        private set

    fun open() {
        fade.to(1f, Motion.FADE_MS, Motion.ease)
        timer = owner.scope.launch {
            delay(if (actions.isEmpty()) 2200L else 5000L)
            leaving = true
            fade.to(0f, Motion.FADE_MS, Motion.ease) { owner.clearToast(this@ToastState) }
        }
    }

    fun cancel() {
        timer?.cancel()
        fade.stop()
    }

    fun pick(action: ToastAction, at: Rect) {
        cancel()
        owner.clearToast(this)
        action.onClick(at)
    }
}

/** Above the dock, or 16 dp above the gesture bar. Never takes a tap that is not on it. */
@Composable
internal fun ToastLayer(theme: Theme, overlays: Overlays, modifier: Modifier) {
    val state = overlays.toast ?: return
    val bars = WindowInsets.navigationBars
    Box(
        modifier
            .fillMaxWidth()
            .layout { m, c ->
                val dock = overlays.dockHeight
                val lift = if (dock > 0) dock + 8.dp.roundToPx() else 16.dp.roundToPx() + bars.getBottom(this)
                val p = m.measure(c)
                layout(p.width, p.height + lift) {
                    p.placeWithLayer(0, 0) {
                        alpha = state.shown
                        translationY = if (state.leaving) 0f else (1f - state.shown) * 8.dp.toPx()
                    }
                }
            }
            .padding(horizontal = 16.dp),
        Alignment.Center,
    ) { ToastBody(theme, state) }
}

private val ActionPress = PressLook(radius = Radius.bar)

@Composable
private fun ToastBody(theme: Theme, state: ToastState) {
    Row(
        Modifier
            .surface(theme.bg.overlay, theme.stroke.strong, Radius.bar)
            .semantics { liveRegion = LiveRegionMode.Polite }
            .defaultMinSize(minHeight = 48.dp)
            .padding(start = 21.dp, end = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            state.text,
            Type.labelL,
            theme.text.primary,
            Modifier.weight(1f, fill = false).padding(top = 8.dp, end = 14.dp, bottom = 8.dp),
        )
        for (a in state.actions) {
            val anchor = remember(a) { Anchor() }
            Box(
                Modifier
                    .anchor(anchor)
                    .tap(theme, ActionPress) { state.pick(a, anchor.bounds()) }
                    .defaultMinSize(minHeight = 48.dp)
                    .padding(horizontal = 12.dp),
                Alignment.Center,
            ) { Text(a.text, Type.labelL, theme.accent.text, maxLines = 1) }
        }
    }
}
