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
    const val ENTER_MS = 300
    const val LEAVE_MS = 240

    /** As long as the thread takes to come over the screen it was started from. */
    const val IN_PLACE_MS = 200
    private const val UNDER = 0.24f
    private const val SHADE = 0.45f
    private const val FOLLOW = 0.42f
    private const val SHRINK = 0.1f
    val Rest = ScreenPose()

    /** It has come all the way; what it covers is in the shade, and comes to light again as it goes. */
    val Front = ScreenPose(dim = SHADE)

    /**
     * Where a screen comes from, and where it goes: all the way to the side and whole. Two screens never show through each
     * other, and nothing has to be blended for it.
     */
    fun aside(width: Float) = ScreenPose(width)

    /** The screen below goes along a little, to the side the one above it, at [x], leaves free. */
    fun under(x: Float, width: Float): Float = if (width <= 0f) 0f else -width * UNDER * (1f - abs(x) / width).coerceIn(0f, 1f) * (if (x < 0f) -1f else 1f)

    /** Under the finger: the screen follows and shrinks, the one below comes to light. [dx] is signed by the edge. */
    fun held(dx: Float, width: Float): ScreenPose {
        val p = (abs(dx) / width).coerceIn(0f, 1f)
        return ScreenPose(dx * FOLLOW, 1f - SHRINK * minOf(1f, p * 1.6f), 1f, 1f - p)
    }

    /** Where a screen goes that was let go past the point of no return. */
    fun thrown(from: ScreenPose, width: Float) = ScreenPose(sign(if (from.x == 0f) 1f else from.x) * width, 1f - SHRINK)
}
