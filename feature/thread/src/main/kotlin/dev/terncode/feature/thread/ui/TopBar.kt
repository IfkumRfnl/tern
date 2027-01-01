package dev.terncode.feature.thread.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.EnvDot
import dev.terncode.design.components.HairlineProgress
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.Text
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Anchor
import dev.terncode.design.overlay.anchor
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Motion
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.design.tokens.edge
import dev.terncode.design.tokens.hairline
import dev.terncode.design.tokens.tabular
import dev.terncode.feature.thread.model.BarRule
import dev.terncode.feature.thread.view.ThreadFrame
import dev.terncode.feature.thread.view.Workspace
import kotlinx.coroutines.delay

/** Whether the bar is there, and whether it has an edge. Read in draw only. */
@Stable
internal class BarState {
    val rule = BarRule()
    var hidden by mutableStateOf(false)
        private set

    fun moved(delta: Float, top: Float, left: Float) {
        if (rule.moved(delta, top, left)) hidden = rule.hidden
    }

    fun show() {
        if (rule.show()) hidden = false
    }
}

internal interface BarActions {
    fun back()
    fun title()
    fun workspace()
    fun more(at: Anchor)
}

/** `.tbar`: 60 dp under the status bar. It goes while the list moves down; the band behind the status bar stays. */
@Composable
internal fun ThreadBar(theme: Theme, frame: ThreadFrame, state: BarState, behind: Boolean, line: () -> Boolean, actions: BarActions) {
    val gone = remember { Animatable(0f) }
    LaunchedEffect(state.hidden) { gone.animateTo(if (state.hidden) 1f else 0f, tween(Motion.NAV_MS, easing = Motion.ease)) }
    // T3's header-border: not seen in the dark.
    val edge = theme.edge
    val status = WindowInsets.statusBars
    Box(Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().graphicsLayer { translationY = -gone.value * HEIGHT.toPx() }) {
            Row(
                Modifier.fillMaxWidth()
                    .drawBehind {
                        drawRect(theme.bg.base)
                        val h = hairline()
                        if (edge.alpha > 0f && line()) drawRect(edge, Offset(0f, size.height - h), Size(size.width, h))
                    }
                    .windowInsetsPadding(status)
                    .heightIn(min = HEIGHT)
                    .graphicsLayer { alpha = 1f - gone.value }
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) { Contents(theme, frame, actions) }
            HairlineProgress(theme, late(behind), Modifier.align(Alignment.BottomCenter))
        }
        // What slides up does not shine through behind the clock.
        Spacer(Modifier.fillMaxWidth().windowInsetsTopHeight(status).drawBehind { drawRect(theme.bg.base) })
    }
}

internal val HEIGHT = 60.dp

/** [on], once it has lasted: a thread that catches up at once shows no line. */
@Composable
private fun late(on: Boolean): Boolean {
    var isLate by remember { mutableStateOf(false) }
    LaunchedEffect(on) {
        if (on) delay(LATE_MS)
        isLate = on
    }
    return on && isLate
}

private const val LATE_MS = 3_000L

@Composable
private fun RowScope.Contents(theme: Theme, frame: ThreadFrame, actions: BarActions) {
    IconButton(theme, Icons.Back, "Back", size = 22.dp, onClick = actions::back)
    Column(
        Modifier.weight(1f).tap(theme, TitlePress, label = "Scroll to the start", onClick = actions::title)
            .semantics(mergeDescendants = true) { heading() }.defaultMinSize(minHeight = 52.dp).padding(top = 4.dp, end = 4.dp),
    ) {
        Text(frame.title, Type.titleM, theme.text.primary, maxLines = 1)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(frame.project, Type.labelM, theme.text.secondary, Modifier.weight(1f, fill = false), maxLines = 1)
            Spacer(Modifier.size(8.dp, 1.dp))
            EnvDot(theme, tintOf(theme, frame.machine.tint), online = frame.machine.online)
            Spacer(Modifier.size(4.dp, 1.dp))
            Text(frame.machine.name, Type.labelM, theme.text.secondary, Modifier.weight(1f, fill = false), maxLines = 1)
            // T3's subtitle: project · machine · origin; while the link retries, that says so instead.
            (frame.linkNote ?: frame.origin)?.let { Text(" · $it", Type.labelM, theme.text.secondary, Modifier.weight(1f, fill = false), maxLines = 1) }
        }
    }
    WorkspaceChip(theme, frame.workspace, actions::workspace)
    val at = remember { Anchor() }
    IconButton(theme, Icons.More, "More", Modifier.offset(x = (-2).dp).anchor(at), size = 22.dp) { actions.more(at) }
}

private val TitlePress = PressLook(radius = Radius.input)
private val ChipPress = PressLook(radius = Radius.input)
private val Stacked = Type.ui(12f, 15f, 500).tabular()

/** `.wchip`: lines added over lines removed. A plain mark in the bar, as T3's header buttons: no box around it. */
@Composable
private fun WorkspaceChip(theme: Theme, w: Workspace, onClick: () -> Unit) {
    Box(
        Modifier.tap(theme, ChipPress, onClick = onClick)
            .semantics { contentDescription = if (w.hasChanges) "Workspace, ${w.added} lines added, ${w.removed} removed" else "Workspace" }
            .defaultMinSize(48.dp, 48.dp).padding(horizontal = 8.dp),
        Alignment.Center,
    ) {
        if (!w.hasChanges) {
            Icon(Icons.Branch, theme.text.secondary, size = 20.dp)
        } else {
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.Center) {
                if (w.added > 0 || w.removed == 0) Text("+${w.added}", Stacked, theme.status.success, maxLines = 1)
                if (w.removed > 0) Text("−${w.removed}", Stacked, theme.status.dangerText, maxLines = 1)
            }
        }
    }
}

/** The colours of the machines, as in the inbox. */
internal fun tintOf(theme: Theme, index: Int): Color = when (index.mod(4)) {
    0 -> theme.marks.env.studio
    1 -> theme.marks.env.laptop
    2 -> theme.marks.env.cloud
    else -> theme.marks.env.mini
}
