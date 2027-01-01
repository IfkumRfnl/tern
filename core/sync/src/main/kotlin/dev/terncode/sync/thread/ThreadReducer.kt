// Ported from T3 Code packages/client-runtime/src/state/orchestrationV2Projection.ts at 7a93e6fa (MIT, see NOTICE).
package dev.terncode.sync.thread

import dev.terncode.protocol.model.AppThread
import dev.terncode.protocol.model.Checkpoint
import dev.terncode.protocol.model.Entity
import dev.terncode.protocol.model.EventPayload
import dev.terncode.protocol.model.InterruptRequestItem
import dev.terncode.protocol.model.Message
import dev.terncode.protocol.model.ProviderThread
import dev.terncode.protocol.model.ProviderTurn
import dev.terncode.protocol.model.Run
import dev.terncode.protocol.model.RunAttempt
import dev.terncode.protocol.model.RunStatus
import dev.terncode.protocol.model.Subagent
import dev.terncode.protocol.model.ThreadStreamItem
import dev.terncode.protocol.model.TimelineRow
import dev.terncode.protocol.model.TurnItem
import dev.terncode.protocol.model.UserMessageItem
import dev.terncode.sync.list.Chunked
import dev.terncode.sync.list.IdIndex
import dev.terncode.sync.parseOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** A bounded window: the newest ordinal known to be in it. Absent for a complete timeline. */
class PartialWindow(val latestLocalTurnOrdinal: Long?)

/**
 * Applies events to one thread. Belongs to the sync thread; [data] is immutable and free to share. Every event replaces
 * whole records. Looking one up, replacing it and replacing its row costs the same in a short and in a long thread.
 */
class ThreadReducer {
    var data: ThreadData? = null
        private set

    private val changes = ChangeLog()
    private val indexes = Array(RecordKind.entries.size) { IdIndex(Entity::id) }
    private val items = IdIndex(TurnItem::id)
    private val timeline = Timeline(changes)

    /** The bodies a marked item is completed from; the stream just sent them, so they are looked for from the end. */
    private val bodies = object : BodyRestore.Source {
        override fun message(id: String) = find(RecordKind.Message, id) as Message?
        override fun checkpoint(id: String) = find(RecordKind.Checkpoint, id) as Checkpoint?
        override fun subagent(id: String) = find(RecordKind.Subagent, id) as Subagent?
    }

    /** What changed since the last call. */
    fun takeChanges(): ThreadChange = changes.take()

    /** Replaces everything: a snapshot, a cached window, or nothing. */
    fun install(next: ThreadData?) {
        data = next
        changes.everything()
        forget()
    }

    /** Another version of the same thread that did not come from an event: merged history, settled items. */
    fun replace(next: ThreadData) {
        val before = data
        data = next
        if (before == null) return install(next)
        if (before.rows !== next.rows) rowsDiffer(before.rows, next.rows)
        if (before.records !== next.records) for (kind in RecordKind.entries) {
            if (before.records[kind] !== next.records[kind]) for (record in next.records[kind]) changes.record(kind, record.id)
        }
        forget()
    }

    /** The stretch between what both lists start and end with, or the few rows in it if none came or went. */
    private fun rowsDiffer(before: Chunked<TimelineRow>, next: Chunked<TimelineRow>) {
        val start = before.firstDifference(next)
        var same = 0
        while (same < minOf(before.size, next.size) - start && before[before.size - 1 - same] === next[next.size - 1 - same]) same++
        if (before.size != next.size) return changes.rowsSpliced(RowSplice(start, before.size - same - start, next.size - same - start))
        for (at in start until before.size - same) if (before[at] !== next[at]) changes.rowReplaced(at)
    }

    /** Back to [before], the last state that was whole: what came since is not told. */
    fun restore(before: ThreadData?) {
        data = before
        changes.clear()
        forget()
    }

    /** Also after a failure: nothing here may be trusted then, only [data]. */
    fun forget() {
        indexes.forEach { it.clear() }
        items.clear()
        timeline.forget()
    }

    /** The message or request with this id, for the outbox. */
    fun record(kind: RecordKind, id: String): Entity? = find(kind, id)

    private fun find(kind: RecordKind, id: String): Entity? {
        val list = data?.records?.get(kind) ?: return null
        val at = indexes[kind.ordinal].find(list, id)
        return if (at < 0) null else list[at]
    }

    private fun run(id: String?): Run? = if (id == null) null else find(RecordKind.Run, id) as Run?

    /** False when the event changed nothing at all, not even the thread's activity time. */
    fun apply(event: ThreadStreamItem.Event, window: PartialWindow?): Boolean {
        val before = data ?: return false
        if (event.threadId != before.thread.id) return false
        when (val p = event.payload) {
            is EventPayload.OfItem -> return applyItem(p.item, activity(event), window)
            is EventPayload.OfMessage -> upsert(RecordKind.Message, p.message, event)
            is EventPayload.OfRun -> applyRun(p.run, event)
            is EventPayload.OfAttempt -> applyAttempt(p.attempt, event)
            is EventPayload.OfNode -> upsert(RecordKind.Node, p.node, event)
            is EventPayload.OfSubagent -> {
                BodyRestore.subagent(p.subagent, find(RecordKind.Subagent, p.subagent.id) as Subagent?)
                upsert(RecordKind.Subagent, p.subagent, event)
            }
            is EventPayload.OfRequest -> upsert(RecordKind.Request, p.request, event)
            is EventPayload.OfCheckpoint -> upsert(RecordKind.Checkpoint, p.checkpoint, event)
            is EventPayload.OfCheckpointScope -> upsert(RecordKind.CheckpointScope, p.scope, event)
            is EventPayload.OfContextTransfer -> upsert(RecordKind.ContextTransfer, p.transfer, event)
            is EventPayload.OfThread -> applyThread(before, p.thread, event)
            is EventPayload.Other -> return false
            is EventPayload.OfPlan, EventPayload.Activity -> touch(event)
            else -> applyRare(before, p, event)
        }
        return true
    }

    private fun applyRare(before: ThreadData, p: EventPayload, event: ThreadStreamItem.Event) {
        when (p) {
            // That a session comes or goes is no activity, as on the server.
            is EventPayload.OfProviderSession -> upsert(RecordKind.ProviderSession, p.session, before.updatedAt)
            is EventPayload.SessionDetached -> detach(p.sessionId)
            is EventPayload.OfProviderThread -> applyProviderThread(p.thread, event)
            is EventPayload.OfProviderTurn -> applyProviderTurn(p.turn, event)
            is EventPayload.Visit -> setThread(before.thread.withVisit(p.lastVisitedAt, p.opens), before.updatedAt)
            is EventPayload.OfPullRequestLink -> PullRequestLinks.updated(before.thread, p.link)?.let { setThread(before.thread.withPullRequests(it), before.updatedAt) }
            else -> error("not a rare event: $p")
        }
    }

    /** When the thread was last active, once [event] is in it. */
    private fun activity(event: ThreadStreamItem.Event): String = if (event.cleanup) data?.updatedAt ?: event.occurredAt else event.occurredAt

    private fun touch(event: ThreadStreamItem.Event) {
        data = data?.with(updatedAt = activity(event))
    }

    private fun setThread(thread: AppThread, updatedAt: String) {
        data = data?.with(thread = thread, updatedAt = updatedAt)
        changes.thread()
    }

    private fun applyThread(before: ThreadData, thread: AppThread, event: ThreadStreamItem.Event) = setThread(
        thread,
        when (event.type) {
            // Reordering and refreshes of links keep the orchestrator's activity time, as the server does.
            "thread.active-reordered", "thread.pull-request-synced", "thread.issue-synced" -> thread.updatedAt
            // Visits, tags and tool overrides are not activity.
            "thread.visited", "thread.tags-updated", "thread.tool-overrides-updated", "thread.marked-unread" -> before.updatedAt
            else -> activity(event)
        },
    )

    private fun upsert(kind: RecordKind, record: Entity, event: ThreadStreamItem.Event) = upsert(kind, record, activity(event))

    private fun upsert(kind: RecordKind, record: Entity, updatedAt: String) {
        val before = data ?: return
        val list = before.records[kind]
        val at = indexes[kind.ordinal].find(list, record.id)
        if (at < 0) indexes[kind.ordinal].appended(record.id, list.size)
        data = before.with(records = before.records.with(kind, if (at < 0) list + record else list.with(at, record)), updatedAt = updatedAt)
        changes.record(kind, record.id)
    }

    private fun detach(id: String) {
        val before = data ?: return
        val list = before.records[RecordKind.ProviderSession]
        val at = indexes[RecordKind.ProviderSession.ordinal].find(list, id)
        if (at < 0) return
        data = before.with(records = before.records.with(RecordKind.ProviderSession, list.removed(at)))
        indexes[RecordKind.ProviderSession.ordinal].removed(id)
        changes.record(RecordKind.ProviderSession, id)
    }

    private fun applyProviderThread(thread: ProviderThread, event: ThreadStreamItem.Event) {
        upsert(RecordKind.ProviderThread, thread, event)
        val now = data ?: return
        if (!event.cleanup && thread.appThreadId == now.thread.id && !thread.isQueuedPlaceholder && now.thread.activeProviderThreadId != thread.id) {
            setThread(now.thread.withActiveProviderThread(thread.id), now.updatedAt)
        }
    }

    /** Usage is sent once; an update without it must not take it away. */
    private fun applyProviderTurn(turn: ProviderTurn, event: ThreadStreamItem.Event) {
        if (turn.tokenUsage == null && !isCompacted(turn)) turn.tokenUsage = (find(RecordKind.ProviderTurn, turn.id) as ProviderTurn?)?.tokenUsage
        upsert(RecordKind.ProviderTurn, turn, event)
    }

    /** OpenCode's last report leaves the size of the context out if the session was compacted after that step. */
    private fun isCompacted(turn: ProviderTurn) = turn.completedAt != null && turn.turnTokenUsage != null &&
        ((turn.nativeTurnRef?.parseOrNull() as? JsonObject)?.get("driver") as? JsonPrimitive)?.content == "opencode"

    private fun applyRun(run: Run, event: ThreadStreamItem.Event) {
        val known = run(run.id)
        upsert(RecordKind.Run, run, event)
        // T3 checks every row at every run event. Rows that passed once only change when a run's class does.
        if (TurnItemVisibility.classOf(known) != TurnItemVisibility.classOf(run) || !timeline.isChecked) hideRows()
        if (known?.status == RunStatus.Queued && run.status != RunStatus.Queued) showQueuedInput(run.id)
    }

    private fun applyAttempt(attempt: RunAttempt, event: ThreadStreamItem.Event) {
        val known = find(RecordKind.Attempt, attempt.id) as RunAttempt?
        upsert(RecordKind.Attempt, attempt, event)
        val superseded = TurnItemVisibility.isSuperseded(attempt)
        val sameForRows = superseded == (known != null && TurnItemVisibility.isSuperseded(known)) &&
            (!superseded || (known?.runId == attempt.runId && known.rootNodeId == attempt.rootNodeId))
        if (!sameForRows || !timeline.isChecked) hideRows()
    }

    private fun hideRows() {
        val now = data ?: return
        val rows = timeline.hidden(now)
        if (rows !== now.rows) data = now.withTimeline(rows = rows)
    }

    private fun isVisible(now: ThreadData, item: TurnItem): Boolean =
        TurnItemVisibility.isVisible(item, run(item.runId), now.records.attempts, now.items)

    /**
     * A user item kept for a queued run is hidden until the run leaves the queue. Items in the list were loaded or
     * streamed, so they are not checked against the window.
     */
    private fun showQueuedInput(runId: String?) {
        for (item in data?.items ?: return) {
            if (runId != null && item.runId != runId) continue
            if (item !is UserMessageItem || item.inputIntent != "queued_turn") continue
            val now = data ?: return
            if (isVisible(now, item)) data = now.withTimeline(rows = timeline.upserted(now, item, null, null))
        }
    }

    /**
     * Older caches can hold back delivered queued input that a former rule hid. Request cards kept outside the window
     * must not be pulled into the timeline.
     */
    fun restoreCachedVisibility() {
        hideRows()
        showQueuedInput(null)
    }

    private fun applyItem(item: TurnItem, occurredAt: String, window: PartialWindow?): Boolean {
        val before = data ?: return false
        BodyRestore.item(item, bodies)
        val at = items.find(before.items, item.id)
        val previous = if (at < 0) null else before.items[at]
        previous?.deferredWork?.let { item.deferredWork = it }
        if (previous == null && window != null && timeline.isOutside(before, item, run(item.runId), window)) return false
        if (at < 0) items.appended(item.id, before.items.size)
        data = before.withTimeline(items = if (at < 0) before.items + item else before.items.with(at, item), updatedAt = occurredAt)
        // Only interrupt requests can change whether another item shows.
        if (item is InterruptRequestItem || previous is InterruptRequestItem) hideRows()
        val now = data ?: return true
        val rows = if (isVisible(now, item)) timeline.upserted(now, item, run(item.runId), window) else timeline.without(now.rows, item.id)
        if (rows !== now.rows) data = now.withTimeline(rows = rows)
        return true
    }
}
