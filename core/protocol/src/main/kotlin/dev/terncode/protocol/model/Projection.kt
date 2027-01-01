package dev.terncode.protocol.model

import dev.terncode.protocol.json.Id
import kotlinx.serialization.Serializable

/** A row of the visible timeline: what to show and where it came from. Its position is its index; the wire's is not kept up. */
@Serializable
class TimelineRow(val position: Long, val visibility: Visibility, val sourceThreadId: Id, val sourceItemId: Id, val item: TurnItem) {
    fun with(item: TurnItem): TimelineRow = TimelineRow(position, visibility, sourceThreadId, sourceItemId, item)
}

/**
 * The parts of a thread projection the app models; the rest of the wire projection is dropped.
 * The setters are for the decoders and the restore step only, before the projection is shared.
 */
@Serializable
class ThreadProjection(val thread: AppThread) {
    var runs: List<Run> = emptyList(); internal set
    var attempts: List<RunAttempt> = emptyList(); internal set
    var nodes: List<ExecutionNode> = emptyList(); internal set
    var subagents: List<Subagent> = emptyList(); internal set
    var providerSessions: List<ProviderSession> = emptyList(); internal set
    var providerThreads: List<ProviderThread> = emptyList(); internal set
    var providerTurns: List<ProviderTurn> = emptyList(); internal set
    var runtimeRequests: List<RuntimeRequest> = emptyList(); internal set
    var messages: List<Message> = emptyList(); internal set
    var plans: List<Plan> = emptyList(); internal set
    var turnItems: List<TurnItem> = emptyList(); internal set
    var checkpointScopes: List<CheckpointScope> = emptyList(); internal set
    var checkpoints: List<Checkpoint> = emptyList(); internal set
    var contextTransfers: List<ContextTransfer> = emptyList(); internal set
    var visibleTurnItems: List<TimelineRow> = emptyList(); internal set
    var updatedAt: String = ""; internal set

    companion object {
        /** For whoever writes a projection out again: the lists are taken as they are. */
        fun build(thread: AppThread, fill: Builder.() -> Unit): ThreadProjection = ThreadProjection(thread).also { Builder(it).fill() }
    }

    class Builder internal constructor(private val to: ThreadProjection) {
        fun work(runs: List<Run>, attempts: List<RunAttempt>, nodes: List<ExecutionNode>, subagents: List<Subagent>) {
            to.runs = runs
            to.attempts = attempts
            to.nodes = nodes
            to.subagents = subagents
        }

        fun providers(sessions: List<ProviderSession>, threads: List<ProviderThread>, turns: List<ProviderTurn>, transfers: List<ContextTransfer>) {
            to.providerSessions = sessions
            to.providerThreads = threads
            to.providerTurns = turns
            to.contextTransfers = transfers
        }

        fun content(requests: List<RuntimeRequest>, messages: List<Message>, scopes: List<CheckpointScope>, checkpoints: List<Checkpoint>) {
            to.runtimeRequests = requests
            to.messages = messages
            to.checkpointScopes = scopes
            to.checkpoints = checkpoints
        }

        fun timeline(items: List<TurnItem>, rows: List<TimelineRow>, updatedAt: String) {
            to.turnItems = items
            to.visibleTurnItems = rows
            to.updatedAt = updatedAt
        }
    }
}

@Serializable
class ThreadSnapshot(val snapshotSequence: Long, val projection: ThreadProjection) {
    var historyCursor: String? = null; internal set
    var hasMoreHistory: Boolean? = null; internal set
    var latestLocalTurnOrdinal: Long? = null; internal set
    var turnItemsOmitLocalVisible: Boolean = false; internal set

    /** False when the snapshot had none of the history fields: then it is the whole timeline. */
    val isBounded: Boolean get() = historyCursor != null || hasMoreHistory != null || latestLocalTurnOrdinal != null

    fun withHistory(cursor: String?, more: Boolean, ordinal: Long?): ThreadSnapshot = apply {
        historyCursor = cursor
        hasMoreHistory = more
        latestLocalTurnOrdinal = ordinal
    }
}

/**
 * The body of one `/history` response: rows older than what is loaded, or the work behind one row. [detached]: the page ends
 * before the cursor asked with, and rows between are not in it. [hasEarlierUserMessage]: the page lacks a human user turn and
 * one is before [nextCursor] (T3 #48561). [bytes]: how long the body was, which bounds what one tap may load.
 */
class HistoryPage(
    val items: List<TimelineRow>, val nextCursor: String?, val hasMoreHistory: Boolean, val subagents: List<Subagent>, val messages: List<Message> = emptyList(),
    val detached: Boolean = false, val hasEarlierUserMessage: Boolean = false, val bytes: Int = 0,
)

/** What an event replaces: a whole entity. */
sealed interface EventPayload {
    class OfThread(val thread: AppThread) : EventPayload
    class OfRun(val run: Run) : EventPayload
    class OfMessage(val message: Message) : EventPayload
    class OfItem(val item: TurnItem) : EventPayload
    class OfRequest(val request: RuntimeRequest) : EventPayload
    class OfPlan(val plan: Plan) : EventPayload
    class OfSubagent(val subagent: Subagent) : EventPayload
    class OfCheckpoint(val checkpoint: Checkpoint) : EventPayload
    class OfAttempt(val attempt: RunAttempt) : EventPayload
    class OfNode(val node: ExecutionNode) : EventPayload
    class OfProviderSession(val session: ProviderSession) : EventPayload
    class SessionDetached(val sessionId: String) : EventPayload
    class OfProviderThread(val thread: ProviderThread) : EventPayload
    class OfProviderTurn(val turn: ProviderTurn) : EventPayload
    class OfCheckpointScope(val scope: CheckpointScope) : EventPayload
    class OfContextTransfer(val transfer: ContextTransfer) : EventPayload
    class Visit(val lastVisitedAt: String?, val opens: RawJson?) : EventPayload
    class OfPullRequestLink(val link: RawJson) : EventPayload

    /** A known event about records this client does not keep: only the thread's activity time moves. */
    data object Activity : EventPayload

    /** An event type or item type this client does not model. The cursor still advances past it. */
    data object Other : EventPayload
}

sealed interface ThreadStreamItem {
    class Snapshot(val snapshot: ThreadSnapshot) : ThreadStreamItem
    /** [cleanup]: the server tidied up after itself, which is no activity of the thread. */
    class Event(
        val sequence: Long, val type: String, val payload: EventPayload, val threadId: String = "", val occurredAt: String = "", val cleanup: Boolean = false,
    ) : ThreadStreamItem
    data object Synchronized : ThreadStreamItem
    class Unknown(val kind: String) : ThreadStreamItem
}
