// After T3 Code packages/client-runtime/src/state/threadHistoryAutoLoad.ts at db11a56cf (MIT, see NOTICE).
package dev.terncode.feature.thread.model

import kotlin.math.max
import kotlin.math.min

/** What the list knows of its older history. [leading]: the oldest entry shown, which changes when a page comes in above. */
internal class HistoryEdge(val more: Boolean, val loading: Boolean, val failed: Boolean, val leading: Any?) {
    /** T3 compares its boundaries by this: a page that came changes it, a live append does not. */
    fun sameAs(other: HistoryEdge?) = other != null && more == other.more && leading == other.leading
}

/**
 * Where the list stands, in pixels. [above]: from the top of what is loaded to the top of the screen. [room]: the screen's
 * height. [farthest]: the most the list can be scrolled, or [Float.MAX_VALUE] when it is far more than a few screens.
 * [held]: the list is being placed by the app (a jump to a message), not by the user.
 */
internal class HistoryView(val above: Float, val room: Float, val farthest: Float, val nanos: Long, val held: Boolean = false) {
    val millis: Double get() = nanos / 1_000_000.0
}

/**
 * T3's rule for older history: it is fetched while the user scrolls up towards it, before the top is reached. The top is
 * near when it is within max(700 px, 1.25 screens), less for a list that is short, more by 0.6 s of the speed of the
 * scroll, and never more than max(2400 px, 3 screens). One page at a time; once one has come in and the list has been
 * laid out, the next one follows while the user still goes up and the top is within max(500 px, 0.75 screens), up to 4
 * in a row. A failed page stops it until the error is gone. T3's gap seams are not here: Tern does not take pruned
 * windows. Unlike T3, a scroll is told by what the hand moved, so the list that holds what is read in place as a page
 * comes in above is never taken for a scroll down. Pure, main thread.
 */
internal class HistoryAutoLoad {
    enum class Phase { Idle, Requesting, Loading, Settling, PausedError }

    var phase = Phase.Idle
        private set
    private var goesOn = false
    private var loads = 0
    private var edge: HistoryEdge? = null
    private var started = 0.0

    /** The last scroll and its smoothed speed in px/s (up is negative); none after a placement by the app. */
    private var lastAt = Double.NaN
    private var speed = 0f

    fun reset() {
        phase = Phase.Idle
        goesOn = false
        loads = 0
        edge = null
        lastAt = Double.NaN
        speed = 0f
    }

    /** The hand moved the list by [delta] px (up is negative). True: ask for the next older page. */
    fun scrolled(delta: Float, view: HistoryView, now: HistoryEdge): Boolean = on(Event.Scroll, view, now, delta)

    /** The hand pulls down at the very top. True: ask for the next older page. */
    fun pulled(view: HistoryView, now: HistoryEdge): Boolean = on(Event.Intent, view, now, 0f)

    /** What the list knows of its history changed (a page was asked for, came, or failed). */
    fun synced(view: HistoryView, now: HistoryEdge) {
        on(Event.Sync, view, now, 0f)
    }

    /** The list was laid out after a page came. True: the next page follows. */
    fun settled(view: HistoryView, now: HistoryEdge): Boolean = on(Event.Settled, view, now, 0f)

    private enum class Event { Scroll, Intent, Sync, Settled }

    private fun on(event: Event, view: HistoryView, now: HistoryEdge, delta: Float): Boolean {
        if (view.room <= 0f) return false
        if (now.failed) {
            phase = Phase.PausedError
            if (view.held) still(null) else if (event == Event.Scroll || event == Event.Settled) still(view)
            return false
        }
        when (phase) {
            Phase.PausedError -> {
                phase = Phase.Idle
                if (view.held) still(null) else if (event == Event.Scroll || event == Event.Settled) still(view)
                return false
            }
            Phase.Requesting, Phase.Loading -> {
                val up = track(event, view, delta)
                goesOn = goesOn(event, view, up)
                return when {
                    now.loading -> false.also { phase = Phase.Loading }
                    !now.sameAs(edge) -> false.also { settle(view) }
                    phase == Phase.Loading -> false.also { phase = Phase.Idle }
                    view.millis - started >= START_TIMEOUT_MS -> {
                        phase = Phase.Idle
                        if (event == Event.Scroll || event == Event.Intent) idle(event, view, now, delta) else false
                    }
                    else -> false
                }
            }
            Phase.Settling -> {
                if (event != Event.Settled && view.millis - started >= SETTLE_TIMEOUT_MS) {
                    phase = Phase.Idle
                    if (view.held) still(null)
                    return if (event == Event.Scroll || event == Event.Intent) idle(event, view, now, delta) else false
                }
                if (event != Event.Settled) {
                    val up = if (event == Event.Scroll && !view.held) direction(delta).also { sample(view, delta) } else null
                    goesOn = goesOn(event, view, up)
                    if (view.held) still(null)
                    return false
                }
                if (view.held) still(null) else still(view)
                val chain = goesOn && !now.loading && !now.sameAs(edge) && loads < MOST_IN_A_ROW
                phase = Phase.Idle
                if (!chain) return false
                val near = max(view.room * GOES_ON_SCREENS, GOES_ON_PX)
                return if (now.more && max(0f, view.above) <= near) request(loads + 1, view, now) else false
            }
            Phase.Idle -> return idle(event, view, now, delta)
        }
    }

    private fun idle(event: Event, view: HistoryView, now: HistoryEdge, delta: Float): Boolean {
        if (view.held) return false.also { still(null) }
        when (event) {
            Event.Settled -> return false.also { still(view) }
            Event.Sync -> return false.also { if (lastAt.isNaN()) still(view) }
            Event.Intent -> {
                still(view)
                if (now.loading || !now.more) return false
                return if (max(0f, view.above) <= reach(view.room)) request(1, view, now) else false
            }
            Event.Scroll -> {
                val up = direction(delta)
                sample(view, delta)
                if (now.loading || up != true || !now.more) return false
                return if (max(0f, view.above) <= reach(view.room, max(0f, -speed), view.farthest)) request(1, view, now) else false
            }
        }
    }

    private fun request(count: Int, view: HistoryView, now: HistoryEdge): Boolean {
        phase = Phase.Requesting
        goesOn = true
        loads = count
        edge = now
        started = view.millis
        return true
    }

    private fun settle(view: HistoryView) {
        phase = Phase.Settling
        started = view.millis
    }

    /** A scroll while a page is on its way; the direction it went, if it went one. */
    private fun track(event: Event, view: HistoryView, delta: Float): Boolean? {
        if (view.held) return null.also { still(null) }
        if (event == Event.Settled) still(view)
        if (event != Event.Scroll) return null
        return direction(delta).also { sample(view, delta) }
    }

    /** Only up chains: T3 drops the chain on a scroll the other way or a placement by the app. */
    private fun goesOn(event: Event, view: HistoryView, up: Boolean?): Boolean =
        goesOn && !view.held && !(event == Event.Scroll && up == false)

    private fun direction(delta: Float): Boolean? = if (delta < -EPSILON_PX) true else if (delta > EPSILON_PX) false else null

    private fun sample(view: HistoryView, delta: Float) {
        val dt = view.millis - lastAt
        speed = if (!lastAt.isNaN() && dt > 0 && dt <= SPEED_RESET_MS) {
            val instant = (delta / max(dt, MIN_SAMPLE_MS) * 1_000).toFloat().coerceIn(-MOST_SPEED, MOST_SPEED)
            speed * 0.6f + instant * 0.4f
        } else 0f
        lastAt = view.millis
    }

    /** At rest: [view] null forgets the last scroll. */
    private fun still(view: HistoryView?) {
        lastAt = view?.millis ?: Double.NaN
        speed = 0f
    }

    companion object {
        private const val SCREENS = 1.25f
        private const val LEAST_PX = 700f
        private const val MOST_SCREENS = 3f
        private const val MOST_PX = 2_400f
        private const val MOST_OF_SCROLL = 0.65f
        private const val LOOKAHEAD_S = 0.6f
        const val MOST_IN_A_ROW = 4
        const val START_TIMEOUT_MS = 1_500.0
        const val SETTLE_TIMEOUT_MS = 500.0
        private const val MOST_SPEED = 8_000f
        private const val SPEED_RESET_MS = 400.0
        private const val MIN_SAMPLE_MS = 8.0
        private const val EPSILON_PX = 1f
        private const val GOES_ON_SCREENS = 0.75f
        private const val GOES_ON_PX = 500f

        /** T3 resolveThreadHistoryPrefetchDistance: how near the top is near enough, at [speed] px/s. */
        fun reach(room: Float, speed: Float = 0f, farthest: Float = Float.MAX_VALUE): Float {
            val raw = max(room * SCREENS, LEAST_PX)
            val base = if (farthest > 0f && farthest.isFinite() && farthest != Float.MAX_VALUE) min(raw, farthest * MOST_OF_SCROLL) else raw
            val most = max(room * MOST_SCREENS, MOST_PX)
            return min(most, base + speed.coerceIn(0f, MOST_SPEED) * LOOKAHEAD_S)
        }
    }
}
