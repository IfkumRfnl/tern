// Ported from T3 Code packages/client-runtime/src/clock.ts (recordServerClock, toServerClock) and rpc/session.ts at 678a906e
// (MIT, see NOTICE).
package dev.terncode.sync

import java.time.DateTimeException
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/**
 * How far each machine's clock runs ahead of the phone's, so live elapsed times count against the machine's own timestamps.
 * Any thread.
 */
object ServerClock {
    private val offsets = ConcurrentHashMap<String, Long>()

    /**
     * The machine stamped [serverMs] between asking ([askedMs]) and the answer ([receivedMs]), so the offset lies within that
     * window: the one nearest 0 is kept, so clocks that agree read as 0 instead of moving every timer by the network's delay.
     * Null forgets it: an older machine does not say.
     */
    fun record(environmentId: String, serverMs: Long?, askedMs: Long, receivedMs: Long) {
        if (serverMs == null) {
            offsets.remove(environmentId)
            return
        }
        offsets[environmentId] = when {
            serverMs > receivedMs -> serverMs - receivedMs
            serverMs < askedMs -> serverMs - askedMs
            else -> 0
        }
    }

    /** An ISO time in epoch ms, or null for what is none. */
    fun millis(iso: String): Long? = try {
        Instant.parse(iso).toEpochMilli()
    } catch (_: DateTimeException) {
        null
    }

    fun offset(environmentId: String): Long = offsets[environmentId] ?: 0

    /** A time the machine stamped, on the phone's clock. 0 stays 0: no time. */
    fun toPhone(environmentId: String, serverMs: Long): Long = if (serverMs == 0L) 0 else serverMs - offset(environmentId)
}
