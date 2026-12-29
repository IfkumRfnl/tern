package dev.terncode.feature.inbox.row

import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.spring
import kotlin.math.abs
import kotlin.math.max

/**
 * T3's swipe (apps/mobile/src/features/home/thread-swipe-actions.tsx at 2fe9f9329, over RNGH's ReanimatedSwipeable).
 * Distances in dp, speeds in dp per second. Pure, so it is tested without a screen.
 */
internal object SwipeRules {
    /** The system's back gesture owns this much at either edge. */
    const val EDGE = 24f

    /** How far a finger moves before it is a swipe. */
    const val SLOP = 10f

    /** One button's slot, its circle, its icon (`ACTION_ITEM_WIDTH`, `ACTION_CIRCLE_SIZE`, `ACTION_ICON_SIZE`). */
    const val SLOT = 58f
    const val CIRCLE = 36f
    const val ICON = 15f

    /** The word under the circle: 2 dp lower, at least 14 dp high (`ACTION_LABEL_OFFSET`, `ACTION_LABEL_MIN_HEIGHT`). */
    const val LABEL_GAP = 2f
    const val LABEL_HEIGHT = 14f

    /** Buttons come in from 22 dp further right and 78 % of their size. */
    const val ENTRY_SLIDE = 22f
    const val ENTRY_SCALE = 0.78f

    /** The row slides off, then folds (`dismiss`). */
    const val LEAVE_MS = 220
    const val FOLD_MS = 180

    /** Let go past this share of the buttons and the row stays open (`rightThreshold`). */
    private const val OPEN_SHARE = 0.42f

    /** RNGH adds this much of the speed to where the finger let go. */
    private const val TOSS = 0.05f

    /** `THREAD_SWIPE_SPRING`: damping 26, mass 0.7, stiffness 330, without overshoot (clamped where it is used). */
    val Spring = spring<Float>(dampingRatio = 26f / (2f * kotlin.math.sqrt(330f * 0.7f)), stiffness = 330f / 0.7f)

    /** Reanimated's `Easing.out(Easing.cubic)`. */
    val OutCubic = Easing { 1f - (1f - it) * (1f - it) * (1f - it) }

    enum class Start { Undecided, Swipe, NotMine }

    fun start(dx: Float, dy: Float): Start = when {
        abs(dy) > SLOP && abs(dy) > abs(dx) -> Start.NotMine
        abs(dx) < SLOP -> Start.Undecided
        else -> Start.Swipe
    }

    /** All buttons side by side. */
    fun buttons(count: Int): Float = SLOT * count

    /** Past this, letting go runs the first button: the buttons and 44 dp, or 58 % of the list less its 32 dp of edges. */
    fun fullSwipe(buttons: Float, listWidth: Float): Float = max(buttons + 44f, (listWidth - 32f) * 0.58f)

    /** Whether the row stays open after a finger lets go at [dx] (0 or less) with [speed]; [wasOpen]: it was open when the finger came. */
    fun staysOpen(dx: Float, speed: Float, buttons: Float, wasOpen: Boolean): Boolean {
        val toss = dx + TOSS * speed
        return if (wasOpen) toss < -buttons * (1f - OPEN_SHARE) else toss < -buttons * OPEN_SHARE
    }
}
