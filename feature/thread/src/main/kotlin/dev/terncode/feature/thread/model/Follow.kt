package dev.terncode.feature.thread.model

/**
 * Whether the list keeps to its end while the thread grows (NOTES.md: it stops the moment a finger is down or the list
 * moves up, and resumes only at the very end). Pure; distances in dp, the main thread only.
 */
class Follow {
    /** The user is at the end, or was when they last moved the list. */
    var sticks = true
        private set
    var fingers = 0
        private set

    /** Entries that came while the user was elsewhere. */
    var missed = 0
        private set

    /** The list may be moved to its end now. */
    val follows: Boolean get() = sticks && fingers == 0

    fun fingerDown() {
        fingers++
    }

    fun fingerUp() {
        if (fingers > 0) fingers--
    }

    /** The user has moved the list by [delta] (up is negative); [left] is how far it is from its end. */
    fun moved(delta: Float, left: Float) {
        if (delta == 0f) return
        sticks = if (delta < 0) fingers == 0 && left < TOUCHING else left < NEAR
        if (sticks) missed = 0
    }

    /** Something in the list was opened or closed at a tap: what is under the finger stays where it is. */
    fun opened(left: Float) {
        sticks = left < NEAR
        if (sticks) missed = 0
    }

    fun grew(entries: Int) {
        if (!sticks) missed += entries
    }

    /** Asked for: the button, a message the user sends. */
    fun toEnd() {
        sticks = true
        missed = 0
    }

    /** The button that leads back. */
    fun offersJump(left: Float): Boolean = !sticks && left >= NEAR

    companion object {
        const val NEAR = 40f
        private const val TOUCHING = 4f
    }
}

/** The top bar goes while the list moves down and is back when it moves up, near the start, or at the end. Pure, dp. */
class BarRule {
    var hidden = false
        private set
    private var travel = 0f

    /** [top] is how far the list is from its start, [left] from its end. Returns whether [hidden] changed. */
    fun moved(delta: Float, top: Float, left: Float): Boolean {
        travel = if (delta > 0 == travel > 0) travel + delta else delta
        val now = when {
            top < START -> false
            travel < -TRAVEL -> false
            travel > TRAVEL -> left >= Follow.NEAR
            else -> hidden
        }
        return (now != hidden).also { hidden = now }
    }

    fun show(): Boolean = hidden.also {
        hidden = false
        travel = 0f
    }

    companion object {
        private const val START = 64f
        private const val TRAVEL = 6f
    }
}
