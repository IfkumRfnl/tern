// Ported from T3 Code packages/client-runtime/src/state/threadStatus.ts (resolveThreadListStatus,
// resolveThreadListRowStatus), state/threadSettled.ts (hasUnseenRunFailure), state/models.ts
// (resolveThreadWorkingStartedAt) and apps/mobile/src/features/threads/thread-list-v2-items.tsx (threadRowStatusLabel and
// the row's timer) at 2fe9f932 (#48707) (MIT, see NOTICE). The connection statuses are T3's resolveThreadConnectionStatus
// (state/models.ts) and `remoteWorking` that of state/threadShell.ts (createEnvironmentThreadShellAtoms), same commit.
package dev.terncode.feature.inbox.sync

import dev.terncode.feature.inbox.model.InboxRow
import dev.terncode.feature.inbox.model.LinkPhase
import dev.terncode.feature.inbox.model.RowStatus
import dev.terncode.feature.inbox.model.RowStatusKind
import dev.terncode.feature.inbox.model.ThreadFacts
import dev.terncode.protocol.model.Captains
import dev.terncode.protocol.model.RunStatus
import dev.terncode.protocol.model.ShellThread
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** T3's statuses of a thread in a list. */
internal enum class ListStatus { Connecting, Reconnecting, Offline, Approval, Input, Request, Preparing, Working, Waiting, Failed, Limited, Ready }

/**
 * What a row knows of its machine: [link], and [remoteWorking], a task it delegated works on a linked machine.
 */
data class RowLink(val link: LinkPhase = LinkPhase.Connected, val remoteWorking: Boolean = false) {
    companion object {
        val CONNECTED = RowLink()
    }
}

internal object RowStatuses {
    /**
     * What the row shows in place of its time; null for its time, or for Done, which the row's unread mark makes ([InboxRow.shown]).
     * [captainSince]: threads of this captain work since then, 0 when that is not known; null: none does.
     */
    fun of(t: ShellThread, facts: ThreadFacts, link: RowLink = RowLink.CONNECTED, childAsks: ChildAsks = ChildAsks.Nothing, captainSince: Long? = null): RowStatus? {
        val own = rowStatus(t, facts, link)
        // T3 `captainRowStatus`: between its turns a captain works through its threads.
        val status = if (captainSince != null && link.link == LinkPhase.Connected && (own == ListStatus.Waiting || own == ListStatus.Ready)) ListStatus.Working else own
        val kind = when (status) {
            ListStatus.Connecting -> RowStatusKind.Connecting
            ListStatus.Reconnecting -> RowStatusKind.Reconnecting
            ListStatus.Offline -> RowStatusKind.Offline
            ListStatus.Approval -> RowStatusKind.Approval
            ListStatus.Input -> if (waitsOnlyOnUser(t, childAsks)) RowStatusKind.NeedsYou else RowStatusKind.Input
            ListStatus.Request -> RowStatusKind.Request
            ListStatus.Preparing -> RowStatusKind.SettingUp
            ListStatus.Working -> if (isGoalActive(t)) RowStatusKind.Goal else RowStatusKind.Working
            ListStatus.Waiting -> RowStatusKind.Waiting
            ListStatus.Failed -> RowStatusKind.Failed
            ListStatus.Limited -> RowStatusKind.Limited
            ListStatus.Ready -> return null
        }
        val since = when (status) {
            ListStatus.Preparing, ListStatus.Working -> listOfNotNull(workingStartedAt(t).takeIf { own == status }, captainSince).filter { it > 0 }.minOrNull() ?: 0
            ListStatus.Waiting -> ShellRows.millis(t.latestRunCompletedAt)
            else -> 0
        }
        return RowStatus(kind, since)
    }

    /** T3 `waitsOnlyOnUserAction`: no question to answer; the agent waits on work only the user can finish. */
    private fun waitsOnlyOnUser(t: ShellThread, childAsks: ChildAsks) =
        childAsks != ChildAsks.Question && t.pendingRuntimeRequest?.kind != "user_input" && BackgroundTasks.needsUser(t.pendingBackgroundTasks)

    /** T3 `resolveThreadListStatus`. The run's status is the one the thread's activity has ([ShellRows.statusOf]). */
    fun status(t: ShellThread, facts: ThreadFacts, link: RowLink = RowLink.CONNECTED): ListStatus {
        val p = facts.pending
        val runtime = ShellRows.statusOf(t)
        val connection = connection(t, runtime, link.link)
        return when {
            p.approval -> ListStatus.Approval
            p.question -> ListStatus.Input
            // A guest is waiting on the owner; the agent's own requests come first.
            p.guests > 0 -> ListStatus.Request
            connection != null -> connection
            runtime == RunStatus.Running && t.blockedOnThreadWait -> ListStatus.Waiting
            runtime == RunStatus.Preparing -> ListStatus.Preparing
            runtime in WORKING -> ListStatus.Working
            runtime == RunStatus.Idle -> ListStatus.Waiting
            link.remoteWorking -> ListStatus.Working
            runtime == RunStatus.Failed -> if (t.lastErrorClass == "usage_limit") ListStatus.Limited else ListStatus.Failed
            else -> ListStatus.Ready
        }
    }

    /** T3 `resolveThreadListRowStatus`: a failure the user has already opened settles to ready, like Done. */
    fun rowStatus(t: ShellThread, facts: ThreadFacts, link: RowLink = RowLink.CONNECTED): ListStatus {
        val status = status(t, facts, link)
        // A runtime failure without a failed run has nothing to date it, so it stays.
        if (status != ListStatus.Failed || t.status != RunStatus.Failed) return status
        return if (hasUnseenRunFailure(t)) status else ListStatus.Ready
    }

    /** T3 `hasUnseenRunFailure`: only the run dates the failure; one without a completion time is dated by its start. */
    fun hasUnseenRunFailure(t: ShellThread): Boolean {
        if (t.status != RunStatus.Failed) return false
        val visited = ShellRows.millis(t.lastVisitedAt)
        if (t.lastVisitedAt.isNullOrEmpty()) return true
        val failedAt = ShellRows.millis(t.latestRunCompletedAt ?: t.latestRunStartedAt ?: t.latestRunRequestedAt)
        if (failedAt == 0L || visited == 0L) return true
        return failedAt > visited
    }

    /** T3 `resolveThreadWorkingStartedAt`: from the start of the work the activity owns, never its last activity. 0: none. */
    fun workingStartedAt(t: ShellThread): Long {
        t.activityRunStartedAt?.let { return ShellRows.millis(it) }
        if (t.latestRunCompletedAt == null && t.latestRunId != null && t.latestRunId == t.activeRunId) {
            return ShellRows.millis(t.latestRunStartedAt).takeIf { it > 0 } ?: ShellRows.millis(t.latestRunRequestedAt)
        }
        return 0
    }

    /**
     * T3 `resolveThreadConnectionStatus`: only work the machine would be doing is in doubt while it is away; what ended
     * stays as it ended. Idle counts when the agent awaits background work, as [ShellRows.statusOf] has it.
     */
    private fun connection(t: ShellThread, runtime: RunStatus?, link: LinkPhase): ListStatus? {
        val live = runtime in ACTIVE || runtime == RunStatus.Idle && t.status != RunStatus.Failed && BackgroundTasks.hold(t.pendingBackgroundTasks)
        if (!live) return null
        return when (link) {
            LinkPhase.Connected -> null
            LinkPhase.Connecting -> ListStatus.Connecting
            LinkPhase.Reconnecting -> ListStatus.Reconnecting
            LinkPhase.Offline -> ListStatus.Offline
        }
    }

    /** T3 `isChildRunLive`. */
    fun isLive(t: ShellThread): Boolean = ShellRows.statusOf(t) in ACTIVE

    /** T3: its own run, background wait or failure outranks work it delegated elsewhere. */
    fun ownsState(t: ShellThread): Boolean = ShellRows.statusOf(t).let { it in ACTIVE || it == RunStatus.Idle || it == RunStatus.Failed }

    /** T3 `delegatedChildIsWorking`. */
    fun delegatedIsWorking(t: ShellThread): Boolean = ShellRows.statusOf(t) in ACTIVE && !t.blockedOnThreadWait

    /** T3 `captainWork`: since when the threads [of] a captain work, as the user's request of its last turn has it. Null: none does. */
    fun captainSince(captain: ShellThread, of: List<ShellThread>): Long? {
        val at = of.filter { ShellRows.statusOf(it) in ACTIVE && !it.blockedOnThreadWait && !Captains.asksUser(it) }
        if (at.isEmpty()) return null
        val since = at.map(::workingStartedAt).filter { it > 0 }.minOrNull() ?: return 0
        // Work that began after the captain's last turn is not from that request.
        val ended = ShellRows.millis(captain.latestRunCompletedAt)
        val asked = ShellRows.millis(captain.latestUserMessageAt)
        return if (asked > 0 && ended >= since) minOf(asked, since) else since
    }

    private fun isGoalActive(t: ShellThread): Boolean =
        (runCatching { t.goal?.parse() }.getOrNull() as? JsonObject)?.get("status") == JsonPrimitive("active")

    private val ACTIVE = setOf(RunStatus.Preparing, RunStatus.Queued, RunStatus.Starting, RunStatus.Running, RunStatus.Waiting)
    private val WORKING = setOf(RunStatus.Queued, RunStatus.Starting, RunStatus.Running, RunStatus.Waiting)
}

/** The connection laid over a row the store had, which knows its status but not its thread. */
internal object LinkOverlay {
    fun on(row: InboxRow, link: LinkPhase): InboxRow {
        val kind = when (link) {
            LinkPhase.Connected -> return row
            LinkPhase.Connecting -> RowStatusKind.Connecting
            LinkPhase.Reconnecting -> RowStatusKind.Reconnecting
            LinkPhase.Offline -> RowStatusKind.Offline
        }
        return if (row.status?.kind in LIVE) row.withStatus(RowStatus(kind)) else row
    }

    /** What a stored row says of work in hand. Its Waiting may be a thread wait as well as background work. */
    private val LIVE = setOf(RowStatusKind.SettingUp, RowStatusKind.Working, RowStatusKind.Goal, RowStatusKind.Waiting)
}
