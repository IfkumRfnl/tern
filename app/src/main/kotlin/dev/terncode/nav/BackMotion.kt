package dev.terncode.nav

import kotlin.math.abs
import kotlin.math.sign

/** Where a screen is drawn. [x] in pixels, [dim] is what lies over the screen below. */
data class ScreenPose(val x: Float = 0f, val scale: Float = 1f, val alpha: Float = 1f, val dim: Float = 0f) {
    /** Between this and [to] at [t] (0 to 1). */
    fun towards(to: ScreenPose, t: Float) = ScreenPose(
        x + (to.x - x) * t,
        scale + (to.scale - scale) * t,
        alpha + (to.alpha - alpha) * t,
        dim + (to.dim - dim) * t,
    )
}

/** The numbers of the prototype's core.js (`pushScreen`, `edgeBack`). Pure. */
object BackMotion {
    const val ENTER_MS = 220
    const val LEAVE_MS = 200
    private const val ASIDE = 0.26f
    private const val FOLLOW = 0.42f
    private const val SHRINK = 0.1f
    private const val OUT = 0.75f

    val Rest = ScreenPose()

    /** Where a screen comes from, and where it goes when it is closed without a gesture. */
    fun aside(width: Float) = ScreenPose(width * ASIDE, alpha = 0f)

    /** Under the finger: the screen follows and shrinks, the one below comes to light. [dx] is signed by the edge. */
    fun held(dx: Float, width: Float): ScreenPose {
        val p = (abs(dx) / width).coerceIn(0f, 1f)
        return ScreenPose(dx * FOLLOW, 1f - SHRINK * minOf(1f, p * 1.6f), 1f, 1f - p)
    }

    /** Where a screen goes that was let go past the point of no return. */
    fun thrown(from: ScreenPose, width: Float) = ScreenPose(sign(if (from.x == 0f) 1f else from.x) * width * OUT, 1f - SHRINK, 0f, 0f)
}
