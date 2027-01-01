// Ported from T3 Code packages/client-runtime/src/state/steadyShells.ts (staleRows, checkingIn, refreshing,
// delayedEnvironmentIdsAtom, SYNCING_SHOW_DELAY_MS) at dd4fe805d (#51161) (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.sync.SessionProblem
import dev.terncode.sync.SessionState
import dev.terncode.sync.SessionStatus
import dev.terncode.sync.shell.ShellStatus

/** What a machine of the inbox says of its rows: how it is reached, and how its shell is. */
internal class RowsCheck(val session: SessionStatus, val shell: ShellStatus?, val shellError: String?, val onlyCached: Boolean)

/**
 * Which machines' rows may be out of date while the machine checks in, each once that has lasted [SHOW_DELAY]: coming back
 * to the app shows nothing of it. Of the lane.
 */
internal class SyncingRows(private val now: () -> Long) {
    private val staleSince = HashMap<String, Long>()
    private val syncingSince = HashMap<String, Long>()

    /** Rows of these are dimmed and not shown unread. */
    var stale: Set<String> = emptySet()
        private set

    /** Of these, those that check in rather than retry: the header says "Syncing threads...". */
    var syncing: Set<String> = emptySet()
        private set

    /** When the next one shows; 0 for none. */
    var wakeAt = 0L
        private set

    fun update(machines: Map<String, RowsCheck>) {
        val at = now()
        var wake = Long.MAX_VALUE
        fun delayed(since: HashMap<String, Long>, matches: (RowsCheck) -> Boolean): Set<String> {
            val shown = HashSet<String>()
            val matched = machines.filterValues(matches).keys
            since.keys.retainAll(matched)
            for (id in matched) {
                val showAt = since.getOrPut(id) { at } + SHOW_DELAY
                if (at >= showAt) shown += id else wake = minOf(wake, showAt)
            }
            return shown
        }
        stale = delayed(staleSince) { refreshing(it.session) && staleRows(it) }.let { if (it == stale) stale else it }
        syncing = delayed(syncingSince) { checkingIn(it.session) && staleRows(it) }.let { if (it == syncing) syncing else it }
        wakeAt = if (wake == Long.MAX_VALUE) 0 else wake
    }

    companion object {
        /** T3's 180 ms (`SYNCING_SHOW_DELAY_MS`) showed it nearly every time, and one second still let it flash: coming back over the internet takes one to two. */
        const val SHOW_DELAY = 3_000L

        private val CONNECTING = setOf(SessionState.Resolving, SessionState.Authorizing, SessionState.Opening, SessionState.ConfigSync)

        /**
         * T3 `staleRows`: rows only from the phone's cache, or a shell that is cached without an error (a dropped socket) or
         * catching up (as on coming back to the foreground, until the machine says `synchronized`).
         */
        fun staleRows(m: RowsCheck): Boolean =
            m.onlyCached || m.shell == ShellStatus.Synchronizing || m.shell == ShellStatus.Cached && m.shellError == null

        /** T3 `checkingIn`: connected, or on its first attempt since it last worked. Later retries are not. */
        fun checkingIn(s: SessionStatus): Boolean =
            s.state == SessionState.Ready || s.state in CONNECTING && s.problem == null

        /** T3 `refreshing`: checking in or retrying. Offline, blocked and approval-pending machines keep their own statuses. */
        fun refreshing(s: SessionStatus): Boolean =
            s.state == SessionState.Ready || (s.state in CONNECTING || s.state == SessionState.Backoff) && s.problem != SessionProblem.ApprovalPending
    }
}
