// The phases are those of T3 Code packages/client-runtime/src/connection/presentation.ts (presentConnectionState) and the
// remote work of state/threadShell.ts (remoteWorkAtom) at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.feature.inbox.model.LinkPhase
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.composer.sync.ServerCatalog
import dev.terncode.feature.inbox.sync.EnvironmentRows
import dev.terncode.feature.inbox.sync.TagFilter
import dev.terncode.feature.inbox.sync.TagFiltered
import dev.terncode.sync.SessionProblem
import dev.terncode.sync.SessionState
import dev.terncode.sync.SessionStatus

/** How a machine's connection comes to the rows of its threads. Pure. */
internal object InboxLinks {
    /**
     * T3 `presentConnectionState` reduced to what a row says: the first attempt connects, a later one after a failure
     * reconnects (also while the machine waits for approval), and one that has stopped is offline. [attached]: the machine
     * has come up in this process; [broken]: nothing can connect at all.
     */
    fun phase(status: SessionStatus, attached: Boolean, broken: Boolean): LinkPhase = when {
        status.state == SessionState.Ready -> LinkPhase.Connected
        broken -> LinkPhase.Offline
        !attached -> LinkPhase.Connecting
        status.state == SessionState.Blocked && status.problem == SessionProblem.ApprovalPending -> LinkPhase.Reconnecting
        status.state == SessionState.Blocked || status.state == SessionState.Paused -> LinkPhase.Offline
        status.state == SessionState.Backoff -> LinkPhase.Reconnecting
        status.problem == null -> LinkPhase.Connecting
        else -> LinkPhase.Reconnecting
    }

    /**
     * T3 `remoteWorkAtom`: parents with a task at work on another machine that is connected, by the parent's machine.
     * Each machine comes with whether it is connected.
     */
    fun remoteWork(machines: List<Pair<Boolean, EnvironmentRows>>): Map<String, Set<String>> {
        val by = HashMap<String, HashSet<String>>()
        for ((connected, rows) in machines) {
            if (!connected) continue
            for (parent: ThreadKey in rows.delegatedAtWork()) by.getOrPut(parent.environmentId) { HashSet() } += parent.threadId
        }
        return by
    }

    /** Threads hidden by their tags on any machine (T3 `hiddenThreadKeys`); a machine whose settings are not known hides none. */
    fun hiddenByTags(machines: List<Triple<String, EnvironmentRows, ServerCatalog?>>): Set<ThreadKey> = TagFilter.hidden(
        machines.map { (id, rows, catalog) -> TagFiltered(id, rows.shellThreads, catalog?.let { TagFilter.hiddenTags(it.setting("hideTaggedThreads"), it.setting("hiddenThreadTags")) }) },
    )
}
