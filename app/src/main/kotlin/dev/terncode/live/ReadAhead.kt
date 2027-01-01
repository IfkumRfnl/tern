package dev.terncode.live

import dev.terncode.sync.Cancellable
import dev.terncode.sync.SyncClock
import dev.terncode.sync.thread.ThreadState
import dev.terncode.sync.thread.ThreadStatus

/**
 * Brings the threads that are most likely opened next up to date while the user looks at the list, one after the other, so
 * that they open with their latest and not with what was there on the last visit. What was read once is asked again only
 * for what came after it. Of one machine; sync thread only.
 */
internal class ReadAhead(
    private val hub: ThreadHub,
    private val clock: SyncClock,
    /** Somebody looks at the app, and the connection is not paid by the byte. */
    private val mayRead: () -> Boolean,
    private val came: (threadId: String, ThreadState) -> Unit,
) {
    data class Next(val threadId: String, val activityAt: Long)

    private class Read(val activityAt: Long, val at: Long)

    private var wanted: List<Next> = emptyList()
    private val read = HashMap<String, Read>()
    private var isOnline = false
    private var watch: ThreadHub.Watch? = null
    private var now: Next? = null
    private var timer: Cancellable? = null

    /** For the tests and the evidence. */
    var reads = 0
        private set

    fun online(on: Boolean) {
        if (on == isOnline) return
        isOnline = on
        if (on) next() else leave()
    }

    /** The likeliest first. Also told when somebody looks again. */
    fun want(all: List<Next>) {
        wanted = all
        read.keys.retainAll(all.mapTo(HashSet()) { it.threadId })
        if (now == null) next()
    }

    private fun next() {
        if (!isOnline || now != null) return
        timer?.cancel()
        timer = null
        if (!mayRead()) return
        val at = clock.elapsedMillis()
        var soonest = Long.MAX_VALUE
        for (n in wanted) {
            val r = read[n.threadId]
            if (r != null && r.activityAt >= n.activityAt) continue
            // A thread that works changes all the time.
            val wait = if (r == null) 0 else r.at + AGAIN - at
            if (wait > 0) {
                soonest = minOf(soonest, wait)
                continue
            }
            timer = clock.after(PAUSE) {
                timer = null
                if (isOnline && mayRead()) look(n)
            }
            return
        }
        if (soonest < Long.MAX_VALUE) timer = clock.after(soonest) {
            timer = null
            next()
        }
    }

    private fun look(n: Next) {
        // Whoever has it open keeps it up to date.
        if (hub.isShown(n.threadId)) return over(n)
        now = n
        reads++
        timer = clock.after(LIMIT) {
            timer = null
            over(n)
        }
        watch = hub.watch(n.threadId) { _, _ -> }
        check(n)
    }

    /** A thread that nothing happened in says nothing when it has caught up, so it is asked. */
    private fun check(n: Next) {
        clock.after(CHECK) {
            val state = watch?.state
            if (now != n || state == null) return@after
            if (hub.session(n.threadId)?.isCaughtUp == true) {
                came(n.threadId, state)
                over(n)
            } else if (state.status == ThreadStatus.Deleted) over(n)
            else check(n)
        }
    }

    private fun over(n: Next) {
        read[n.threadId] = Read(n.activityAt, clock.elapsedMillis())
        leave()
        next()
    }

    private fun leave() {
        timer?.cancel()
        timer = null
        now = null
        watch?.close()
        watch = null
    }

    companion object {
        /** Of each machine. Fewer than are kept in memory (LeftThreads), so that the last visited ones stay there too. */
        const val MOST = 10
        private const val PAUSE = 400L
        private const val CHECK = 100L
        private const val LIMIT = 15_000L
        const val AGAIN = 30_000L
    }
}
