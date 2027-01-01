package dev.terncode.feature.thread.model

import kotlin.math.abs
import kotlin.math.exp

/**
 * A distance that closes by itself: a critically damped spring, soft at both ends and never past its goal. What is added
 * on the way keeps the speed it has, so that one movement goes over into the next. Pure; pixels and seconds.
 */
class Glide(private val stiffness: Float) {
    var left = 0f
        private set
    private var speed = 0f

    val isOver: Boolean get() = abs(left) < CLOSE && abs(speed) < SLOW

    /** [most]: what is farther than that is not shown on its way. */
    fun add(by: Float, most: Float = Float.MAX_VALUE) {
        val whole = left + by
        left = whole.coerceIn(-most, most)
        // The rest of the way is not seen: it comes as what has been on its way for a while, fast and slowing down.
        if (left != whole) speed = -stiffness * left
    }

    fun step(seconds: Float) {
        val fade = exp(-stiffness * seconds)
        val push = speed + stiffness * left
        speed = (speed - push * stiffness * seconds) * fade
        left = (left + push * seconds) * fade
        if (isOver) end()
    }

    fun end() {
        left = 0f
        speed = 0f
    }

    companion object {
        private const val CLOSE = 0.4f
        private const val SLOW = 20f

        /** A frame that came late moves nothing farther than two at 60 Hz would have. */
        private const val LONGEST = 0.034f

        fun seconds(nanos: Long): Float = (nanos / 1e9f).coerceIn(0.001f, LONGEST)
    }
}
