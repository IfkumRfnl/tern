package dev.terncode.feature.composer.model

/** How long the buttons of a request ignore taps after they appeared or moved. */
const val GUARD_MS = 250L

/**
 * Decides whether a tap on a request counts. It counts only when the finger came down at least [GUARD_MS] after the
 * buttons were last seen to appear or move, so a tap that was aimed at something else cannot approve. Times are of the
 * clock of touch events (uptime). Closed until [appeared] is called for the first time.
 */
class GuardClock(private val length: Long = GUARD_MS) {
    private var openFrom = Long.MAX_VALUE

    /** The buttons were drawn for the first time, or in another place. */
    fun appeared(now: Long) {
        openFrom = now + length
    }

    /** Nothing counts until they appear again. */
    fun close() {
        openFrom = Long.MAX_VALUE
    }

    fun accepts(downAt: Long): Boolean = downAt >= openFrom

    /** How long until taps count; null while closed. */
    fun remaining(now: Long): Long? = if (openFrom == Long.MAX_VALUE) null else maxOf(0, openFrom - now)
}
