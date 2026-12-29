// The microphone in its place, the sound in the empty field or over the bar, and a send that waits for the words follow
// T3 Code apps/mobile/src/features/threads/ComposerDictationControl.tsx and voiceInputSession.ts at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.composer

import android.Manifest
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icons
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow

/**
 * What is heard. [isWorking]: it is over, and becomes text. [silent]: nothing was understood, which is no failure.
 * [canRetry]: the recording is still there and can be sent again. [wasCut]: the app was closed in the middle of it.
 */
@Immutable
data class Dictated(
    val isOn: Boolean = false, val isWorking: Boolean = false, val levels: List<Float> = emptyList(), val seconds: Int = 0, val words: String = "", val error: String = "",
    val silent: Boolean = false, val canRetry: Boolean = false, val wasCut: Boolean = false,
)

/** Who listens. */
interface Dictation {
    val state: StateFlow<Dictated>
    val mayListen: Boolean
    fun start(done: (String) -> Unit)
    fun stop()
    fun cancel()
    fun seen()

    /** The composer goes, and nobody cancelled: a recording that was to go along as sound is not lost with it. */
    fun leave() = cancel()

    /** The microphone is in sight: what it needs may get ready. */
    fun shown() = Unit

    /** The recording that did not become text, once more. */
    fun retry(done: (String) -> Unit) = Unit
}

/** Recordings for a model that hears (T3 "Raw audio"). */
interface SoundAsked {
    val isOn: Boolean

    /** The user was never told that there is such a thing. */
    val isNew: Boolean
    fun told()
    fun openSettings()

    /** Listens; what was said is attached to the draft, and [done] hears under which id. The state is that of [Dictation]. */
    fun start(done: (String) -> Unit)

    /** The same with the recording that was kept. */
    fun retry(done: (String) -> Unit) = Unit
}

/** Whether somebody is listened to, and whether that is over: changes twice for a dictation and not with every sound. */
@Stable
internal class Hearing(val by: Dictation, private val heard: State<Dictated>) {
    val now: Dictated get() = heard.value
    val isOn by derivedStateOf { heard.value.isOn }
    val isWorking by derivedStateOf { heard.value.isWorking }
}

@Composable
internal fun rememberHearing(d: Dictation?): Hearing? {
    if (d == null) return null
    val heard = d.state.collectAsState()
    return remember(d, heard) { Hearing(d, heard) }
}

/** The microphone, which stays where it is: it becomes Stop while somebody speaks, and turns while that becomes text. */
@Composable
internal fun MicButton(theme: Theme, control: ComposerControl, h: Hearing) {
    val d = h.by
    LaunchedEffect(d) {
        // After the screen has come.
        delay(SHOWN_MS)
        d.shown()
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) control.listen(d) else control.overlays.toast("Without the microphone nothing can be dictated") }
    when {
        h.isWorking -> Box(Modifier.size(40.dp, 48.dp).semantics { contentDescription = "Transcribing" }, Alignment.Center) { Turning(theme) }
        h.isOn -> Box(Modifier.size(40.dp, 48.dp).tap(theme, label = "Stop dictation") { d.stop() }.semantics { contentDescription = "Stop dictation" }, Alignment.Center) {
            Spacer(Modifier.size(32.dp).surface(theme.accent.subtle, radius = 16.dp))
            Spacer(Modifier.size(11.dp).surface(theme.accent.text, radius = 2.5.dp))
        }
        else -> BarButton(theme, Icons.Mic, "Dictate") { if (d.mayListen) control.listen(d) else ask.launch(Manifest.permission.RECORD_AUDIO) }
    }
}

@Composable
private fun Turning(theme: Theme) {
    val turn = rememberInfiniteTransition(label = "transcribing").animateFloat(0f, 360f, infiniteRepeatable(tween(900, easing = LinearEasing)), label = "turn")
    val ink = theme.accent.text
    Spacer(Modifier.size(18.dp).drawBehind {
        drawArc(ink, turn.value, 270f, useCenter = false, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
    })
}

/** Cancels a dictation with the back key, and when its composer goes. */
@Composable
internal fun DictationEnds(control: ComposerControl, h: Hearing) {
    if (!h.isOn) return
    BackHandler(control.active) { h.by.cancel() }
    DisposableEffect(h) {
        onDispose {
            // Not heard after all, or heard and sent already.
            control.sendsWhenHeard = false
            if (h.by.state.value.isOn) h.by.leave()
        }
    }
}

/** What is said, in the place of the words while there are none. [room]: the pixels up to the controls. */
@Composable
internal fun HeardInField(theme: Theme, h: Hearing, room: () -> Int) {
    val within = Modifier.layout { m, c ->
        val width = room().let { if (it > 0) minOf(it, c.maxWidth) else c.maxWidth }
        val p = m.measure(Constraints.fixedWidth(width))
        layout(p.width, p.height) { p.place(0, 0) }
    }
    Row(within, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        if (h.isWorking) Text("Transcribing…", Type.bodyL, theme.text.tertiary, maxLines = 1) else {
            Wave(theme, { h.now.levels }, Modifier.weight(1f).height(24.dp))
            Clock(theme, h)
        }
    }
}

@Composable
private fun Clock(theme: Theme, h: Hearing) {
    val seconds by remember(h) { derivedStateOf { h.now.seconds } }
    Text("%d:%02d".format(seconds / 60, seconds % 60), Type.labelM, theme.text.secondary, maxLines = 1)
}

/**
 * What floats over the bar and moves nothing: the sound while the field shows words, what was understood so far where
 * that is known, and why nothing came of it (T3 ComposerDictationControl.tsx).
 */
@Composable
internal fun DictationFloat(theme: Theme, control: ComposerControl, h: Hearing) {
    val hasWords by remember(control) { derivedStateOf { control.text.text.isNotEmpty() } }
    val partial by remember(h) { derivedStateOf { h.now.words } }
    val problem by remember(h) { derivedStateOf { h.now.error } }
    if (problem.isNotEmpty()) return DictationNote(theme, control, h, problem)
    if (!h.isOn) return
    if (partial.isNotEmpty()) Over { Text(partial, Type.bodyM, theme.text.primary, Modifier.fillMaxWidth().surface(theme.bg.overlay, theme.stroke.strong, Radius.card).padding(horizontal = 14.dp, vertical = 10.dp), maxLines = 4) }
    else if (hasWords) Over {
        Row(Modifier.width(160.dp).height(36.dp).surface(theme.bg.overlay, theme.stroke.strong, 18.dp).padding(horizontal = 14.dp), Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
            if (h.isWorking) Text("Transcribing…", Type.labelM, theme.text.secondary, maxLines = 1) else {
                Wave(theme, { h.now.levels }, Modifier.weight(1f).height(20.dp))
                Clock(theme, h)
            }
        }
    }
}

/** Nothing understood is said quietly and goes by itself; a failure stays until it is tried again or put away. */
@Composable
private fun DictationNote(theme: Theme, control: ComposerControl, h: Hearing, words: String) {
    val silent = h.now.silent
    LaunchedEffect(words, silent) {
        if (!silent) return@LaunchedEffect
        delay(SILENT_MS)
        h.by.seen()
    }
    Over {
        Row(
            Modifier.surface(theme.bg.overlay, theme.stroke.strong, Radius.card).defaultMinSize(minHeight = 44.dp).padding(start = 14.dp, end = if (silent) 14.dp else 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
            Arrangement.spacedBy(4.dp), Alignment.CenterVertically,
        ) {
            Text(words, Type.bodyM, if (silent) theme.text.secondary else theme.text.primary, Modifier.weight(1f, fill = false).padding(vertical = 8.dp), maxLines = 3)
            if (h.now.canRetry) Button(theme, "Retry", small = true) { control.retry(h.by) }
            if (!silent) IconButton(theme, Icons.Close, "Dismiss", size = 16.dp) { h.by.seen() }
        }
    }
}

/** Above the place it stands in, and taking none there: nothing moves when it comes. */
@Composable
private fun Over(content: @Composable () -> Unit) = Box(
    Modifier.fillMaxWidth().layout { m, c ->
        val p = m.measure(c.copy(minHeight = 0))
        layout(p.width, 0) { p.place(0, -p.height - 8.dp.roundToPx()) }
    },
    Alignment.Center,
) { content() }

private const val SILENT_MS = 2_500L
private const val SHOWN_MS = 800L

@Composable
private fun Wave(theme: Theme, heard: () -> List<Float>, modifier: Modifier) {
    val ink = theme.accent.text
    Spacer(modifier.drawBehind {
        // Read while it is drawn: a sound composes nothing.
        val levels = heard()
        val w = 3.dp.toPx()
        val step = 5.dp.toPx()
        val n = (size.width / step).toInt()
        for (i in 0 until n) {
            val level = levels.getOrElse(levels.size - n + i) { 0f }
            val h = maxOf(w, level * size.height)
            drawRoundRect(ink, Offset(i * step, (size.height - h) / 2), Size(w, h), CornerRadius(w / 2))
        }
    })
}
