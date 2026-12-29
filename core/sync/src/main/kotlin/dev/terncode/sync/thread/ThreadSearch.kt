package dev.terncode.sync.thread

import dev.terncode.sync.Cancellable
import dev.terncode.sync.HistoryLoad
import dev.terncode.sync.HistoryRequest
import dev.terncode.sync.HistoryView
import dev.terncode.sync.SyncPorts

/**
 * Looks a thread up for the outbox as far back as it takes (docs/decisions/011.1 and 011.3): older pages while what is shown
 * proves nothing, five in the first 45 s of a connection and then one a minute, and no more in an hour than [budget] says;
 * and a stream of which nothing is heard counts as one that failed.
 */
internal class ThreadSearch(
    private val threadId: String, private val session: ThreadSession, private val ports: SyncPorts, private val asker: Asker, private val budget: PageBudget = PageBudget(),
) {
    /** Told on the sync thread. */
    interface Asker : ThreadInterest {
        /** What is shown proves nothing, and older pages might. */
        val wantsHistory: Boolean

        /** More of the history is known, or a page could not be had. */
        fun historyCame(isWell: Boolean)

        fun heardNothing(since: Long)

        /** This connection does not look further, or not soon, and what is known proves nothing. */
        fun nothingMore()
    }

    private val now: Long get() = ports.clock.elapsedMillis()

    val reach = ThreadReach(threadId, session)
    private var isConnected = false
    private var connection = 0
    private var connectedAt = 0L
    private var isAsking = false
    private var asked = 0
    private var askedAt = 0L

    /** Pages that could not be had, in a row. */
    private var misses = 0
    private var page: Cancellable? = null
    private var openSince = 0L
    private var silence: Cancellable? = null

    fun connected() {
        disconnected()
        isConnected = true
        connectedAt = now
    }

    fun disconnected() {
        isConnected = false
        connection++
        isAsking = false
        asked = 0
        misses = 0
        page?.cancel()
        page = null
        stopListening()
    }

    /** After anything that can change what is to be done. Cheap when that is nothing. */
    fun update() {
        listen()
        if (!isConnected || isAsking || session.lookUp != LookUp.Synchronized || !asker.wantsHistory) return
        val now = now
        // Pages that cannot be had are failures, and those are waited for.
        if (reach.nextPage() == null || (misses == 0 && (asked >= AT_ONCE || budget.nextAt(now) > now))) asker.nothingMore()
        if (page != null) return
        val due = maxOf(dueAt(now), budget.nextAt(now))
        if (due <= now) return ask(now)
        page = ports.clock.after(due - now) {
            page = null
            update()
        }
    }

    private fun dueAt(now: Long): Long = when {
        asked == 0 || askedAt > now -> now
        misses == 1 -> askedAt + FIRST_WAIT
        misses > 1 -> askedAt + ThreadKnowledge.SLOW
        asked < AT_ONCE && now - connectedAt <= HURRY -> now
        else -> askedAt + ThreadKnowledge.SLOW
    }

    private fun ask(now: Long) {
        val cursor = reach.nextPage() ?: return
        val mine = connection
        isAsking = true
        asked++
        askedAt = now
        budget.take(now)
        ports.http.history(HistoryRequest(threadId, cursor, null, HistoryView.Full)) { loaded ->
            if (mine == connection) {
                isAsking = false
                val isWell = loaded is HistoryLoad.Page && reach.add(cursor, loaded.page)
                misses = if (isWell) 0 else misses + 1
                asker.historyCame(isWell)
                update()
            }
        }
    }

    // A stream that never answers

    private fun listen() {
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
        const val AT_ONCE = 5
        const val HURRY = 45_000L
        const val FIRST_WAIT = 20_000L
        const val FAILING = 30_000L
    }
}

/** How many pages of one thread may be asked for in an hour, whatever connections there are: each is as large as a window. */
internal class PageBudget {
    private val taken = ArrayDeque<Long>()

    private fun forgetOld(now: Long) {
        while (taken.isNotEmpty() && (now - taken.first() >= HOUR || taken.first() > now)) taken.removeFirst()
    }

    fun take(now: Long) {
        forgetOld(now)
        taken += now
    }

    /** [now] or before it: at once. */
    fun nextAt(now: Long): Long {
        forgetOld(now)
        return if (taken.size < MOST) now else taken[taken.size - MOST] + HOUR
    }

    private companion object {
        const val MOST = 30
        const val HOUR = 3_600_000L
    }
}
