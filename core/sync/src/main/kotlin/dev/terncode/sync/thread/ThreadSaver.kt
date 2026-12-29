// Ported from T3 Code packages/client-runtime/src/state/threads.ts and cachePersistence.ts at 58a4e59 (MIT, see NOTICE).
package dev.terncode.sync.thread

import dev.terncode.sync.Cancellable
import dev.terncode.sync.SyncPorts

/**
 * Keeps the newest state of one thread in the store: half a second after the first change, then at most every ten seconds,
 * and at the end. Only what was committed, with the cursor of that commit. A thread that ended is not written again, and
 * nothing is after [close].
 */
internal class ThreadSaver(private val core: ThreadCore, private val ports: SyncPorts, cached: CachedThread?) {
    /** The snapshot handed to the store last, or waiting for it. */
    var queued: CachedThread? = cached
        private set
    private var saved: CachedThread? = cached

    /** What may differ between [saved] and [queued]. */
    private val changes = ChangeLog().also { if (cached == null) it.everything() }
    private var timer: Cancellable? = null
    private var savedOnce = false
    private var isClosed = false

    /** Set when a snapshot proved that the server pages. */
    var acceptsBounded = true

    fun queue() {
        snapshot()?.let(::queue)
    }

    private fun queue(snapshot: CachedThread) {
        if (isClosed) return
        queued = snapshot
        core.unsaved.moveTo(changes)
        if (timer == null) timer = ports.clock.after(if (savedOnce) PAUSE else FIRST_DELAY, ::due)
    }

    /** Another version of what is in the store. */
    fun queueRepaired(snapshot: CachedThread) {
        changes.everything()
        queue(snapshot)
    }

    private fun due() {
        timer = null
        if (isClosed || queued === saved) return
        savePending()
        // Holds the next one back; it finds nothing to do if none came.
        timer = ports.clock.after(PAUSE, ::due)
    }

    private fun savePending() {
        val next = queued ?: return
        if (core.state.status == ThreadStatus.Deleted || same(next, saved)) return
        saved = next
        savedOnce = true
        val change = changes.take()
        ports.guarded("save a thread") { ports.store.saveThread(next, change) }
    }

    /** What waits is written. */
    fun flush() {
        if (isClosed) return
        timer?.cancel()
        timer = null
        // An expanded timeline queues nothing but repairs, which must survive leaving the thread.
        if (core.state.status != ThreadStatus.Deleted && !core.state.history.expanded) snapshot()?.let {
            queued = it
            core.unsaved.moveTo(changes)
        }
        savePending()
    }

    fun close() {
        flush()
        isClosed = true
    }

    fun discard(threadId: String) {
        if (isClosed) return
        timer?.cancel()
        timer = null
        queued = null
        saved = null
        changes.everything()
        ports.guarded("remove a thread") { ports.store.removeThread(threadId) }
    }

    private fun snapshot(): CachedThread? {
        val data = core.state.data ?: return null
        val history = core.state.history
        // A complete bounded snapshot still proves that the server pages.
        return CachedThread(data, core.cursor, if (acceptsBounded || history.isPartial) history else null)
    }

    private fun same(a: CachedThread, b: CachedThread?): Boolean = b != null && a.data === b.data && a.sequence == b.sequence &&
        a.history.historyCursor == b.history.historyCursor && a.history.hasMoreHistory == b.history.hasMoreHistory &&
        (!a.history.isPartial || a.history.latestLocalTurnOrdinal == b.history.latestLocalTurnOrdinal)

    private companion object {
        const val FIRST_DELAY = 500L
        const val PAUSE = 10_000L
    }
}
