package dev.terncode.design.tokens

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.math.floor
import kotlin.math.max

/** Spacing steps of PLAN.md 3.9. */
object Space {
    val x2 = 2.dp
    val x4 = 4.dp
    val x8 = 8.dp
    val x12 = 12.dp
    val x16 = 16.dp
    val x20 = 20.dp
    val x24 = 24.dp
    val x32 = 32.dp
    val x40 = 40.dp
    val gutter = 16.dp
    val touch = 48.dp
}

object Radius {
    val chip = 8.dp
    val input = 12.dp
    val card = 20.dp
    val bar = 24.dp

    // Off-scale values the prototype uses (NOTES.md).
    val menuItem = 14.dp
    val avatar = 10.dp
    val avatarSmall = 7.dp
    val segment = 9.dp
}

object Motion {
    const val PRESS_MS = 90
    const val FADE_MS = 150
    const val NAV_MS = 220
    const val SHEET_DAMPING = 0.9f
    const val SHEET_STIFFNESS = 400f
    val ease = CubicBezierEasing(0.2f, 0f, 0f, 1f)

    /** CSS `ease`, which the prototype's press overlay uses. */
    val pressEase = CubicBezierEasing(0.25f, 0.1f, 0.25f, 1f)
}

/** Press overlay strength over [Backgrounds.state]. */
object PressAlpha {
    const val ROW = 0.075f
    const val ICON = 0.09f
}

/** A CSS 1 px border: whole device pixels, rounded down, at least one. 2 px on the reference phone, as in the browser. */
fun Density.hairline(): Float = max(1f, floor(1.dp.toPx()))
