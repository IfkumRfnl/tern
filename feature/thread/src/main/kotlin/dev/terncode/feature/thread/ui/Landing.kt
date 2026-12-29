package dev.terncode.feature.thread.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.thread.ThreadModel
import dev.terncode.feature.thread.model.Landed

/** The blocks of the message a search jumped to light up in the accent, and the light fades in about 1.5 s. */
@Composable
internal fun Modifier.lit(theme: Theme, model: ThreadModel, entry: String): Modifier {
    val landed = model.landed
    if (landed == null || landed.entry != entry) return this
    val fade = remember(landed) { Animatable(landed.progress(System.nanoTime())) }
    LaunchedEffect(landed) {
        val left = ((1f - fade.value) * Landed.MILLIS).toInt()
        fade.animateTo(1f, tween(left, easing = LinearEasing))
        if (model.landed === landed) model.landed = null
    }
    val tint = theme.accent.base
    return drawBehind { drawRect(tint, alpha = Landed.alpha(fade.value)) }
}
