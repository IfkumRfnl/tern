// Ported from T3 Code apps/mobile/src/features/threads/ThreadFeed.tsx (the run's live timer and its agents) and
// thread-work-log.tsx (`ThreadThinkingRow`) at bd8b92385, MIT, see NOTICE.
package dev.terncode.feature.thread.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Text
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.icons.Tern
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Motion
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Space
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.design.tokens.tabular
import dev.terncode.feature.thread.ThreadModel
import dev.terncode.feature.thread.model.AgentCount
import dev.terncode.feature.thread.model.EntryGaps
import dev.terncode.feature.thread.model.EntryKind
import dev.terncode.feature.thread.model.LiveRow
import dev.terncode.feature.thread.model.elapsed
import dev.terncode.feature.thread.text.LineMaker
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/**
 * The one line that says a run goes on, always the last of the thread: what is done now, with light running over the
 * words, how long the run has worked since [since] (0: not known), and the tern, which flies as long as it does. [open]: whether what is behind it is shown; null
 * where nothing is. Its words begin where the text of a reply does.
 */
@Composable
internal fun LiveLine(theme: Theme, words: () -> String, since: Long, modifier: Modifier, open: Boolean? = null) {
    Row(modifier.fillMaxWidth().padding(horizontal = Space.gutter).height(48.dp), verticalAlignment = Alignment.CenterVertically) {
        LiveWords(theme, words, Modifier.weight(1f, fill = false).sheen(theme.text.primary))
        if (since > 0) Elapsed(theme, since)
        if (open != null) Icon(if (open) Icons.ChevronDown else Icons.ChevronRight, theme.text.tertiary, Modifier.padding(start = LineMaker.ARROW_GAP.dp), size = LineMaker.ARROW.dp)
        // Last, so that the words stay where they are when it lands.
        Tern(theme.accent.text, Modifier.padding(start = 10.dp), size = 18.dp, flying = true, glides = true, stroke = 1.5.dp)
    }
}

@Composable
internal fun LiveLineThere(model: ThreadModel) = DisposableEffect(model) {
    model.liveLine(true)
    onDispose { model.liveLine(false) }
}

/** Another step composes these words and nothing around them. */
@Composable
private fun LiveWords(theme: Theme, words: () -> String, modifier: Modifier) = Text(words(), Type.labelM, theme.text.secondary, modifier, maxLines = 1)

/** " · 3m 05s". Only these words are composed each second, only while on screen. */
@Composable
private fun Elapsed(theme: Theme, since: Long) {
    val ahead = LocalClockAhead.current
    var now by remember { mutableLongStateOf(System.currentTimeMillis() + ahead) }
    LaunchedEffect(since, ahead) {
        while (true) {
            now = System.currentTimeMillis() + ahead
            delay(1000 - (now - since).mod(1000L))
        }
    }
    val ms = now - since
    if (ms >= 1000) Text(" · ${elapsed(ms)}", Words, theme.text.tertiary, Modifier.clearAndSetSemantics { }, maxLines = 1)
}

/** "Thinking", "Writing", "Waiting on 2 subagents", "Starting Claude": where no work group is that says what goes on. [after]: what stands above it. */
@Composable
internal fun LiveRowItem(theme: Theme, model: ThreadModel, row: LiveRow, after: EntryKind?) {
    // It comes softly, and after the message that asked for it.
    val shown = remember { Animatable(if (model.hasLiveLine) 1f else 0f) }
    LiveLineThere(model)
    LaunchedEffect(shown) { shown.animateTo(1f, tween(Motion.NAV_MS, if (model.flight.entry != null) AFTER_FLIGHT else 0, Motion.ease)) }
    LiveLine(
        theme, { row.text }, model.run?.since ?: 0,
        Modifier.covers(theme, model) { shown.value }.graphicsLayer { alpha = shown.value }.padding(top = EntryGaps.above(after, EntryKind.Work).dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
    )
}

/**
 * Light that runs over the words now and then: the sign that something goes on. Drawn only, and between two runs of it
 * no frame is asked for. Still where the system asks for no motion.
 */
@Composable
private fun Modifier.sheen(light: Color): Modifier {
    val at = remember { mutableFloatStateOf(-1f) }
    LaunchedEffect(Unit) {
        val scale = currentCoroutineContext()[MotionDurationScale]
        snapshotFlow { scale?.scaleFactor != 0f }.collectLatest { moves ->
            at.floatValue = -1f
            while (moves) {
                val start = withFrameNanos { it }
                while (true) {
                    val part = (withFrameNanos { it } - start) / SWEEP_NANOS
                    if (part >= 1f) break
                    at.floatValue = part
                    // One vsync of two at 120 Hz.
                    delay(TICK_MILLIS)
                }
                at.floatValue = -1f
                delay(REST_MILLIS)
            }
        }
    }
    return graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen).drawWithCache {
        val band = BAND.toPx()
        val brush = Brush.horizontalGradient(listOf(light.copy(alpha = 0f), light, light.copy(alpha = 0f)), 0f, band)
        onDrawWithContent {
            drawContent()
            val part = at.floatValue
            if (part >= 0f) translate(left = part * (size.width + band) - band) { drawRect(brush, size = Size(band, size.height), blendMode = BlendMode.SrcAtop) }
        }
    }
}

/** Milliseconds: the message has left the field by then. */
private const val AFTER_FLIGHT = 140

private const val SWEEP_NANOS = 1_100_000_000f
private const val REST_MILLIS = 700L
private const val TICK_MILLIS = 9L
private val BAND = 72.dp

/** "2 active agents" at the end of a run's line: opens their sheet. */
@Composable
internal fun AgentsMark(theme: Theme, agents: AgentCount, modifier: Modifier, onClick: () -> Unit) {
    Row(
        modifier.tap(theme, MarkPress, label = "Open ${agents.label}", onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = "Open ${agents.label}" }
            .defaultMinSize(minHeight = 48.dp).padding(horizontal = 10.dp),
        Arrangement.spacedBy(5.dp),
        Alignment.CenterVertically,
    ) {
        Icon(Icons.Agents, if (agents.active > 0) theme.accent.text else theme.text.tertiary, size = 14.dp)
        Text(agents.label, Type.labelM, if (agents.active > 0) theme.accent.text else theme.text.tertiary, maxLines = 1)
    }
}

private val MarkPress = PressLook(radius = Radius.input)
private val Words = Type.labelM.tabular()
