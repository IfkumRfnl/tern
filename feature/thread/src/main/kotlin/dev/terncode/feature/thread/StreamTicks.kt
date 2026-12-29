// Ported from T3 Code apps/mobile/src/features/threads/threadStreamHaptics.ts at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.thread

/** A new reply ticks at once, one that goes on at most each 320 ms: a fast one is a texture and no buzz. Main thread. */
internal class StreamTicks {
    /** Set while the thread is on screen. */
    var tick: () -> Unit = {}
    private var of: String? = null
    private var last = 0L

    fun grew(entry: String, now: Long) {
        if (entry == of && now - last < THROTTLE_MS) return
        of = entry
        last = now
        tick()
    }

    private companion object {
        const val THROTTLE_MS = 320L
    }
}
