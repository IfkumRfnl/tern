package dev.terncode.feature.inbox.row

import androidx.compose.runtime.withFrameNanos
import dev.terncode.feature.inbox.model.Bucket
import dev.terncode.feature.inbox.model.InboxRow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest

/** A row with a time on it. */
internal interface TickListener {
    /** When the label changes next, in ms since the epoch. */
    fun nextChange(now: Long): Long

    /** Redraw if the label changed. Never a reason to compose anything. */
    fun onTick(now: Long)
}

/**
 * One clock for all labels. It sleeps until the next label changes, so an idle list wakes once a minute or less, and
 * runs in step with the screen: no frames, no ticks (the window is stopped).
 */
internal class Ticker(private val clock: () -> Long = System::currentTimeMillis) {
    private val listeners = ArrayList<TickListener>()
    private val version = MutableStateFlow(0)

    private var due = Long.MAX_VALUE

    fun add(l: TickListener) {
        listeners += l
        changed(l)
    }

    fun remove(l: TickListener) {
        listeners -= l
    }

    /** A listener's label changes at another time now. Wakes the clock only when that is sooner. */
    fun changed(l: TickListener) {
        if (l.nextChange(clock()) < due) version.value++
    }

    suspend fun run() {
        // It may have stood still for long.
        tick()
        version.collectLatest { follow() }
    }

    private fun tick() {
        val at = clock()
        for (i in listeners.indices) listeners[i].onTick(at)
    }

    private suspend fun follow() {
        due = Long.MAX_VALUE
        while (listeners.isNotEmpty()) {
            val now = clock()
            due = dueAt(listeners, now)
            delay((due - now).coerceAtLeast(1))
            withFrameNanos { }
            tick()
        }
        due = Long.MAX_VALUE
    }

    companion object {
        private const val SECOND = 1000L
        private const val MINUTE = 60 * SECOND

        /** The earliest change of any label. Seconds tick together, on the second. */
        fun dueAt(listeners: List<TickListener>, now: Long): Long = listeners.minOf { it.nextChange(now) }

        /** When the label of [row] reads something else: its status's timer, its running time or its age. */
        fun nextLabel(row: InboxRow, now: Long): Long {
            val s = row.shown
            return when {
                // A snoozed row counts down to its wake on the minute.
                row.bucket == Bucket.Snoozed && row.time.snoozedUntil > 0 -> now - now.mod(MINUTE) + MINUTE
                s != null && s.since > 0 -> nextTimer(s.since, now)
                s != null -> Long.MAX_VALUE
                row.working -> nextSecond(now)
                else -> nextAgo(row.time.activityAt, now)
            }
        }

        /** `12s`, then `5m`, then `1h 7m`: seconds for the first minute, minutes after. */
        fun nextTimer(since: Long, now: Long): Long {
            val age = maxOf(0L, now - since)
            val step = if (age < MINUTE) SECOND else MINUTE
            return since + (age / step + 1) * step
        }

        /** A running time changes every second; all of them on the same one. */
        fun nextSecond(now: Long): Long = now - now.mod(SECOND) + SECOND

        /** When `ago` reads something else: minutes, then hours, then days. */
        fun nextAgo(since: Long, now: Long): Long {
            val age = maxOf(0L, now - since)
            val step = when {
                age < 60 * MINUTE -> MINUTE
                age < 24 * 60 * MINUTE -> 60 * MINUTE
                else -> 24 * 60 * MINUTE
            }
            return since + (age / step + 1) * step
        }
    }
}
