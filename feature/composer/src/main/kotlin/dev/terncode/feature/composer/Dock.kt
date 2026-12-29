package dev.terncode.feature.composer

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import dev.terncode.design.components.surface
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.composer.request.RequestControl
import dev.terncode.feature.composer.request.RequestSlot

/**
 * `.dock`: what stands at the bottom of a thread. A request takes the place of [strip] (the run strip of the thread);
 * [queue] are the waiting messages above both; [crown] is the first row of the composer itself.
 */
@Composable
fun ThreadDock(
    theme: Theme,
    composer: ComposerControl,
    requests: RequestControl,
    modifier: Modifier = Modifier,
    queue: @Composable () -> Unit = {},
    strip: @Composable () -> Unit = {},
    crown: @Composable () -> Unit = {},
) {
    Column(modifier.fillMaxWidth().surface(theme.bg.base).dockBottom().padding(horizontal = 12.dp)) {
        queue()
        if (requests.shown == null) strip() else RequestSlot(theme, requests)
        Composer(theme, composer, crown = crown)
    }
}

/** Below the dock: the gesture bar or 10 dp, or the keyboard and 10 dp. Read in layout, so no keyboard frame composes. */
@Composable
internal fun Modifier.dockBottom(): Modifier {
    val bars = WindowInsets.navigationBars
    val ime = WindowInsets.ime
    return layout { m, c ->
        val edge = 10.dp.roundToPx()
        val keyboard = ime.getBottom(this)
        val below = maxOf(bars.getBottom(this), edge, if (keyboard > 0) keyboard + edge else 0)
        val p = m.measure(c.offset(vertical = -below))
        layout(p.width, p.height + below) { p.place(0, 0) }
    }
}
