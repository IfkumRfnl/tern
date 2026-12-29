package dev.terncode.design.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.terncode.design.tokens.Motion
import dev.terncode.design.tokens.Theme
import kotlinx.coroutines.currentCoroutineContext

/**
 * `.sync`: a 2 dp line that runs while the app is behind. Takes no room of its own beyond 2 dp, moves in the draw phase,
 * and asks for no frame while [on] is false. Without motion it is a still bar.
 */
@Composable
fun HairlineProgress(theme: Theme, on: Boolean, modifier: Modifier = Modifier) {
    val alpha = remember { Animatable(if (on) 1f else 0f) }
    var run by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(on) { alpha.animateTo(if (on) 1f else 0f, tween(Motion.FADE_MS, easing = Motion.pressEase)) }
    LaunchedEffect(on) {
        if (!on || currentCoroutineContext()[MotionDurationScale]?.scaleFactor == 0f) return@LaunchedEffect
        val t0 = withFrameNanos { it }
        while (true) withFrameNanos { run = ((it - t0) % PERIOD_NS) / PERIOD_NS.toFloat() }
    }
    val color = theme.accent.base
    val bar = modifier.fillMaxWidth().height(2.dp)
    Spacer(
        (if (on) bar.semantics { progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate } else bar).drawBehind {
            val a = alpha.value
            if (a <= 0f) return@drawBehind
            val w = size.width * 0.38f
            val x = w * (-1f + 3.7f * Motion.ease.transform(run))
            val left = x.coerceAtLeast(0f)
            val right = (x + w).coerceAtMost(size.width)
            if (right > left) drawRect(color, Offset(left, 0f), Size(right - left, size.height), alpha = a)
        },
    )
}

private const val PERIOD_NS = 1_100_000_000L
