package dev.terncode.live

import dev.terncode.sync.EnvironmentSync
import dev.terncode.sync.OpenThread
import dev.terncode.sync.thread.ThreadChange
import dev.terncode.sync.thread.ThreadListener
import dev.terncode.sync.thread.ThreadSession
import dev.terncode.sync.thread.ThreadState

/**
 * The open threads of one machine. The sync core shows a thread to one listener, and a second one ends the first; here
 * a screen, a composer and a row of the inbox can look at the same thread. Sync thread only.
 */
internal class ThreadHub(private val sync: () -> EnvironmentSync, private val problem: (String, Throwable) -> Unit) {
    private inner class Shown(val threadId: String) {
        val watchers = LinkedHashSet<Watch>()
        lateinit var open: OpenThread
        var state = ThreadState.EMPTY

        fun start() {
            open = sync().openThread(threadId) { state, change -> changed(state, change) }
        }

        private fun changed(next: ThreadState, change: ThreadChange) {
            state = next
            // Whoever is told may leave.
            for (w in watchers.toList()) if (!w.isClosed) w.tell(next, change)
        }
    }

    inner class Watch internal constructor(val threadId: String, private val listener: ThreadListener) : AutoCloseable {
        internal var isClosed = false
            private set

        val state: ThreadState get() = shown[threadId]?.state ?: ThreadState.EMPTY

        internal fun tell(state: ThreadState, change: ThreadChange) {
            try {
                listener.changed(state, change)
            } catch (e: Exception) {
                problem("show a thread", e)
            }
        }

        override fun close() {
            if (isClosed) return
            isClosed = true
            val s = shown[threadId] ?: return
            s.watchers -= this
            if (s.watchers.isNotEmpty()) return
            shown.remove(threadId)
            s.open.close()
        }
    }

    private val shown = HashMap<String, Shown>()

    /** The listener is told at once what there is. */
    fun watch(threadId: String, listener: ThreadListener): Watch {
        val watch = Watch(threadId, listener)
        val there = shown[threadId]
        if (there != null) {
            there.watchers += watch
            watch.tell(there.state, ThreadChange.EVERYTHING)
            return watch
        }
        val new = Shown(threadId)
        new.watchers += watch
        shown[threadId] = new
        try {
            new.start()
        } catch (e: RuntimeException) {
            shown.remove(threadId)
            throw e
        }
        return watch
    }

    /** For older pages and the work behind a row; null for a thread nobody looks at. */
    fun session(threadId: String): ThreadSession? = shown[threadId]?.open?.session

    fun isShown(threadId: String) = threadId in shown
}
