// Ported from T3 Code apps/mobile/src/features/read-aloud/readAloudFollow.ts at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.thread.model

/** Whether the list goes with the line that is read. After the user moved it, it waits a while, and until that line is in sight again. Pure; pixels. */
internal class SpokenFollow {
    private var movedAt = 0L
    private var isMoved = false

    fun userMoved(now: Long) {
        isMoved = true
        movedAt = now
    }

    /** Another reading, or the user asked for it. */
    fun restart() {
        isMoved = false
    }

    /** How far the list moves so that the line from [top] on, [height] high, stands well in a view of [room]; 0: not at all. */
    fun delta(top: Float, height: Float, room: Float, now: Long): Float {
        val bottom = top + height
        if (isMoved && (now - movedAt < PAUSE_MS || bottom < 0 || top > room)) return 0f
        isMoved = false
        return if (top >= room * HIGHEST && bottom <= room * LOWEST) 0f else top - room * TARGET
    }

    /** Whether it may go to a line that is not laid out at all. */
    fun mayJump(): Boolean = !isMoved

    companion object {
        const val TARGET = 0.4f
        private const val PAUSE_MS = 3_000L
        private const val HIGHEST = 0.2f
        private const val LOWEST = 0.8f
    }
}
