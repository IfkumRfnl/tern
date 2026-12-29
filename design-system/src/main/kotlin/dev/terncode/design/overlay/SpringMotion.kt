package dev.terncode.design.overlay

import dev.terncode.design.tokens.Motion
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The prototype's spring in closed form: position and velocity at any time since the start, so a late frame lands where
 * it should and the first frame can already be one frame in. Pixels and pixels per second.
 */
internal class SpringMotion(from: Float, val to: Float, v0: Float, private val rest: Float = 0.5f) {
    private val w = sqrt(Motion.SHEET_STIFFNESS)
    private val z = Motion.SHEET_DAMPING
    private val wd = w * sqrt(1f - z * z)
    private val a = from - to
    private val b = (v0 + z * w * a) / wd

    fun position(seconds: Float): Float = to + decay(seconds) * (a * cos(wd * seconds) + b * sin(wd * seconds))

    fun velocity(seconds: Float): Float =
        decay(seconds) * ((b * wd - z * w * a) * cos(wd * seconds) - (a * wd + z * w * b) * sin(wd * seconds))

    /** No later position can differ from [to] by more than [rest]. */
    fun settled(seconds: Float): Boolean = decay(seconds) * (abs(a) + abs(b)) < rest

    private fun decay(seconds: Float) = exp(-z * w * seconds)
}

/** Where a released sheet goes. Pure, so it can be tested without a screen. All in pixels below fully open. */
internal object SheetRules {
    /** A finger pulling past the top moves the sheet this much. */
    const val RESIST = 0.18f
    private const val PROJECT = 0.16f
    private const val KEEP = 0.42f

    enum class Goal { Full, Half, Close }

    /** The release part of `openSheet` in the prototype's core.js. [slack] is its 24 px. */
    fun goal(y: Float, velocity: Float, height: Float, half: Float, full: Boolean, atFull: Boolean, slack: Float): Goal {
        val ahead = y + velocity * PROJECT
        if (!full) return if (ahead < height * KEEP) Goal.Half else Goal.Close
        if (half > 0f && ahead < half / 2 && (atFull || y < half - slack)) return Goal.Full
        return if (ahead < half + (height - half) * KEEP) Goal.Half else Goal.Close
    }

    /** How dark the scrim is: full at the half rest and above, gone when the sheet is. */
    fun dim(y: Float, height: Float, half: Float): Float =
        if (height <= 0f) 0f else (1f - maxOf(0f, y - half) / maxOf(1f, height - half)).coerceIn(0f, 1f)

    fun resisted(raw: Float): Float = if (raw < 0f) raw * RESIST else raw
}
