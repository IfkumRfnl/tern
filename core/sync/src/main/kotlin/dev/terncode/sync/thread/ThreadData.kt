package dev.terncode.sync.thread

import dev.terncode.protocol.model.AppThread
import dev.terncode.protocol.model.Checkpoint
import dev.terncode.protocol.model.CheckpointScope
import dev.terncode.protocol.model.ContextTransfer
import dev.terncode.protocol.model.Entity
import dev.terncode.protocol.model.ExecutionNode
import dev.terncode.protocol.model.Message
import dev.terncode.protocol.model.ProviderSession
import dev.terncode.protocol.model.ProviderThread
import dev.terncode.protocol.model.ProviderTurn
import dev.terncode.protocol.model.Run
import dev.terncode.protocol.model.RunAttempt
import dev.terncode.protocol.model.RuntimeRequest
import dev.terncode.protocol.model.Subagent
import dev.terncode.protocol.model.ThreadProjection
import dev.terncode.protocol.model.TimelineRow
import dev.terncode.protocol.model.TurnItem
import dev.terncode.sync.list.Chunked

enum class RecordKind { Run, Attempt, Node, Subagent, ProviderSession, ProviderThread, ProviderTurn, Request, Message, CheckpointScope, Checkpoint, ContextTransfer }

/** The records of a thread, by kind. Immutable; a change copies the table of lists and the list that changed. */
class Records internal constructor(private val lists: Array<Chunked<Entity>>) {
    internal operator fun get(kind: RecordKind): Chunked<Entity> = lists[kind.ordinal]

    internal fun with(kind: RecordKind, list: Chunked<Entity>): Records = Records(lists.clone().also { it[kind.ordinal] = list })

    @Suppress("UNCHECKED_CAST")
    private fun <T : Entity> of(kind: RecordKind): Chunked<T> = lists[kind.ordinal] as Chunked<T>

    val runs: Chunked<Run> get() = of(RecordKind.Run)
    val attempts: Chunked<RunAttempt> get() = of(RecordKind.Attempt)
    val nodes: Chunked<ExecutionNode> get() = of(RecordKind.Node)
    val subagents: Chunked<Subagent> get() = of(RecordKind.Subagent)
    val providerSessions: Chunked<ProviderSession> get() = of(RecordKind.ProviderSession)
    val providerThreads: Chunked<ProviderThread> get() = of(RecordKind.ProviderThread)
    val providerTurns: Chunked<ProviderTurn> get() = of(RecordKind.ProviderTurn)
    val requests: Chunked<RuntimeRequest> get() = of(RecordKind.Request)
    val messages: Chunked<Message> get() = of(RecordKind.Message)
    val checkpointScopes: Chunked<CheckpointScope> get() = of(RecordKind.CheckpointScope)
    val checkpoints: Chunked<Checkpoint> get() = of(RecordKind.Checkpoint)
    val contextTransfers: Chunked<ContextTransfer> get() = of(RecordKind.ContextTransfer)

    internal companion object {
        fun of(p: ThreadProjection): Records = Records(
            arrayOf(
                list(p.runs), list(p.attempts), list(p.nodes), list(p.subagents), list(p.providerSessions), list(p.providerThreads),
                list(p.providerTurns), list(p.runtimeRequests), list(p.messages), list(p.checkpointScopes), list(p.checkpoints), list(p.contextTransfers),
            ),
        )

        private fun list(of: List<Entity>): Chunked<Entity> = Chunked.of(of)
    }
}

/**
 * What a thread shows. Immutable and shared with the UI: an update makes a new [ThreadData] in which everything that did
 * not change is the very same object. A row's position is its index in [rows].
 */
class ThreadData internal constructor(
    val thread: AppThread,
    val records: Records,
    val items: Chunked<TurnItem>,
    val rows: Chunked<TimelineRow>,
    val updatedAt: String,
) {
    internal fun with(thread: AppThread = this.thread, records: Records = this.records, updatedAt: String = this.updatedAt) =
        ThreadData(thread, records, items, rows, updatedAt)

    internal fun withTimeline(items: Chunked<TurnItem> = this.items, rows: Chunked<TimelineRow> = this.rows, updatedAt: String = this.updatedAt) =
        ThreadData(thread, records, items, rows, updatedAt)

    /** The same lists in the form of the wire, for writing. */
    fun toProjection(): ThreadProjection = ThreadProjection.build(thread) {
        work(records.runs, records.attempts, records.nodes, records.subagents)
        providers(records.providerSessions, records.providerThreads, records.providerTurns, records.contextTransfers)
        content(records.requests, records.messages, records.checkpointScopes, records.checkpoints)
        timeline(items, rows, updatedAt)
    }
}
