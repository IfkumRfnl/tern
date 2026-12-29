// Follows T3 Code apps/mobile/src/features/read-aloud/ReadAloudBar.tsx at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.voice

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.Choice
import dev.terncode.design.page.choose
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type

/**
 * What is read out of [place], above its composer. A tap on the words goes to the reply, or back to the word that is read once
 * that is scrolled out of sight: [away] is where it lies, -1 above and 1 below, 0 in sight; [onSpeed] keeps the speed for
 * the next.
 */
@Composable
fun AloudBar(theme: Theme, aloud: ReadAloud, place: String, overlays: Overlays, away: () -> Int, onWord: () -> Unit, onReply: (String) -> Unit, onSpeed: (Float) -> Unit) {
    val r = aloud.now?.takeIf { it.place == place } ?: return
    Row(
        Modifier.padding(bottom = 6.dp).fillMaxWidth().surface(theme.bg.raised, theme.stroke.subtle, Radius.card).defaultMinSize(minHeight = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when (r.step) {
            AloudStep.Loading -> Box(Modifier.size(48.dp), Alignment.Center) { Turning(theme) }
            AloudStep.Playing -> IconButton(theme, Icons.Pause, "Pause reading", size = 18.dp) { aloud.pause() }
            AloudStep.Paused -> IconButton(theme, Icons.Play, "Resume reading", size = 18.dp, color = theme.accent.text) { aloud.resume() }
        }
        val side = away()
        if (side != 0) Row(
            Modifier.weight(1f).tap(theme, label = "Jump to current", onClick = onWord).padding(vertical = 14.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
        ) {
            Icon(if (side < 0) Icons.ArrowUp else Icons.ArrowDown, theme.text.primary, size = 14.dp)
            Text("Jump to current", Type.labelM, theme.text.primary, maxLines = 1)
        } else Text(
            when (r.step) { AloudStep.Loading -> "Preparing to read"; AloudStep.Playing -> "Reading aloud"; AloudStep.Paused -> "Paused" },
            Type.labelM, theme.text.secondary, Modifier.weight(1f).tap(theme, label = "Go to the reply") { onReply(r.id) }.padding(vertical = 14.dp), maxLines = 1,
        )
        val speed = speedWords(r.speed)
        Box(
            Modifier.defaultMinSize(48.dp, 48.dp).tap(theme) {
                overlays.choose("Speed", AloudChoices.SPEEDS.map { Choice(it, speedWords(it), selected = it == r.speed) }) {
                    aloud.speed(it)
                    onSpeed(it)
                }
            }.semantics { contentDescription = "Reading speed $speed" },
            Alignment.Center,
        ) { Text(speed, Type.labelM, theme.text.secondary, maxLines = 1) }
        IconButton(theme, Icons.Close, "Stop reading", size = 18.dp) { aloud.stop() }
    }
}

/** `1×`, `1.25×`. */
internal fun speedWords(speed: Float) = "${speed.toString().removeSuffix(".0")}×"

@Composable
private fun Turning(theme: Theme) {
    val turn = rememberInfiniteTransition(label = "preparing").animateFloat(0f, 360f, infiniteRepeatable(tween(900, easing = LinearEasing)), label = "turn")
    val ink = theme.accent.text
    Spacer(Modifier.size(18.dp).semantics { contentDescription = "Preparing" }.drawBehind { drawArc(ink, turn.value, 270f, useCenter = false, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round)) })
}
