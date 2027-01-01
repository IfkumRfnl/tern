package dev.terncode.sync.thread

import dev.terncode.sync.Cancellable
import dev.terncode.sync.SyncPorts

/** Looks a thread up for the outbox. A stream of which nothing is heard counts as one that failed (docs/decisions/011.3). */
internal class ThreadSearch(private val session: ThreadSession, private val ports: SyncPorts, private val asker: Asker) {
    /** Told on the sync thread. */
    interface Asker : ThreadInterest {
        fun heardNothing(since: Long)
    }

    private val now: Long get() = ports.clock.elapsedMillis()

    val reach = ThreadReach(session)
    private var isConnected = false
    private var openSince = 0L
    private var silence: Cancellable? = null

    fun connected() {
        disconnected()
        isConnected = true
    }

    fun disconnected() {
        isConnected = false
        stopListening()
    }

    /** After anything that can change whether it is waited for. Cheap when that is nothing. */
    fun update() {
        if (!isConnected || session.lookUp != LookUp.Open || !asker.isWanted) return stopListening()
        if (silence != null) return
        openSince = now
        hearAfter(FAILING)
    }

    private fun stopListening() {
        silence?.cancel()
        silence = null
    }

    private fun hearAfter(millis: Long) {
        silence = ports.clock.after(millis) {
            silence = null
            if (isConnected && session.lookUp == LookUp.Open && asker.isWanted) unheard()
        }
    }

    private fun unheard() {
        val isLate = now - openSince >= FAILING + ThreadKnowledge.SLOW
        hearAfter(if (session.isSilent) ThreadKnowledge.SLOW else FAILING)
        if (!session.isSilent) return
        asker.heardNothing(openSince)
        // Whoever looks at it is shown what there is, and a slow answer must not be begun again and again.
        if (isLate && !asker.isShown && session.isSilent) session.resubscribe()
    }

    private companion object {
        const val FAILING = 30_000L
    }
}
