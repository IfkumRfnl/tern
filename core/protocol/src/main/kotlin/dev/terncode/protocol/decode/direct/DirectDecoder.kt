package dev.terncode.protocol.decode.direct

import dev.terncode.protocol.decode.ThreadDecoder
import dev.terncode.protocol.json.JsonScan
import dev.terncode.protocol.json.JsonScanException
import dev.terncode.protocol.model.AppThread
import dev.terncode.protocol.model.EventPayload
import dev.terncode.protocol.model.HistoryPage
import dev.terncode.protocol.model.Message
import dev.terncode.protocol.model.RawJson
import dev.terncode.protocol.model.ShellSnapshot
import dev.terncode.protocol.model.ShellStreamItem
import dev.terncode.protocol.model.ShellThread
import dev.terncode.protocol.model.Subagent
import dev.terncode.protocol.model.ThreadProjection
import dev.terncode.protocol.model.ThreadSnapshot
import dev.terncode.protocol.model.ThreadStreamItem
import dev.terncode.protocol.model.TimelineRow
import dev.terncode.protocol.model.TurnItem

/** A value that cannot be read. The stream it came on can no longer be trusted: subscribe again. */
class DecodeException(message: String, cause: Throwable) : RuntimeException(message, cause)

/**
 * The app's decoder: hand-written readers that go through the text once and fill the model classes directly. Compared
 * with generated serializers the first use costs little, because there are no descriptors to build and few classes to
 * load: one reader and one jump table per record ([RecordReader], [ItemReader], [ShellReader]). Safe to call from
 * several threads. Every failure is a [DecodeException]; nothing is half applied, because nothing is applied here.
 */
object DirectDecoder {
    fun threadItem(text: String): ThreadStreamItem = guarded { ThreadItemReader(text).read() }

    /** For HTTP bodies and cached windows, which have no `kind`. */
    fun threadSnapshot(text: String): ThreadSnapshot = guarded {
        val r = JsonReader(text, idTable(text))
        SnapshotReader(r).read().also { r.end() }
    }

    fun shellItem(text: String): ShellStreamItem = guarded { ShellReader.item(JsonReader(text)) }

    /** The HTTP route's body, or a cached shell. Null when the server answered that the rows the client holds can resume. */
    fun shellSnapshot(text: String): ShellSnapshot? = guarded {
        val r = JsonReader(text)
        if (r.hasAhead(Keys.RESUMABLE)) null else ShellReader.snapshot(r).also { r.end() }
    }

    /** The rows of a page of older settled threads. */
    fun shellPage(text: String): List<ShellThread> = guarded { ShellReader.page(JsonReader(text)) }

    fun historyPage(text: String): HistoryPage = guarded {
        val r = JsonReader(text, idTable(text))
        var items: List<TimelineRow> = emptyList()
        var subagents: List<Subagent> = emptyList()
        var messages: List<Message> = emptyList()
        var cursor: String? = null
        var more = false
        var detached = false
        var earlier = false
        r.members {
            when (it) {
                Keys.ITEMS -> items = r.list { ItemReader.row(r) }.filterNotNull()
                Keys.SUBAGENTS -> subagents = r.list { RecordReader.subagent(r) }
                Keys.MESSAGES -> messages = r.list { RecordReader.message(r) }
                Keys.NEXT_CURSOR -> cursor = r.stringOrNull()
                Keys.HAS_MORE_HISTORY -> more = r.boolean()
                Keys.DETACHED -> detached = r.boolean()
                Keys.HAS_EARLIER_USER_MESSAGE -> earlier = r.boolean()
                else -> r.skip()
            }
        }
        r.end()
        HistoryPage(items, cursor, more, subagents, messages, detached, earlier, text.length)
    }

    /** One item, as `orchestration.getTurnItem` returns it. Null for a type this client does not know. */
    fun turnItem(text: String): TurnItem? = guarded { JsonReader(text).let { r -> ItemReader.item(r).also { r.end() } } }

    internal fun idTable(text: String): Array<String>? {
        val at = text.lastIndexOf("\"ids\":[")
        if (at < 1) return null
        val start = at + "\"ids\":".length
        val end = JsonScan.endOfValue(text, start)
        val close = JsonScan.skipSpace(text, end)
        if (close >= text.length || text[close] != '}' || JsonScan.skipSpace(text, close + 1) != text.length) return null
        val r = JsonReader(text, null, start)
        val ids = ArrayList<String>()
        r.elements { ids.add(if (r.peek() == '"') r.string() else r.long().toString()) }
        return ids.toTypedArray()
    }

    private inline fun <T> guarded(read: () -> T): T = try {
        read()
    } catch (e: RuntimeException) {
        throw DecodeException("unreadable value: ${e.message}", e)
    }
}

private class SnapshotReader(private val r: JsonReader) {
    private var sequence = -1L
    private var cursor: String? = null
    private var more: Boolean? = null
    private var ordinal: Long? = null
    private var omitted = false
    private var projection: ThreadProjection? = null

    fun read(): ThreadSnapshot {
        r.members { member(it) }
        if (sequence < 0) throw JsonScanException("a snapshot without its sequence")
        return ThreadSnapshot(sequence, projection ?: throw JsonScanException("a snapshot without its projection")).also {
            it.historyCursor = cursor
            it.hasMoreHistory = more
            it.latestLocalTurnOrdinal = ordinal
            it.turnItemsOmitLocalVisible = omitted
        }
    }

    private fun member(key: Int) {
        when (key) {
            Keys.SNAPSHOT_SEQUENCE -> sequence = r.sequence()
            Keys.HISTORY_CURSOR -> cursor = r.stringOrNull()
            Keys.HAS_MORE_HISTORY -> more = r.booleanOrNull()
            Keys.LATEST_LOCAL_TURN_ORDINAL -> ordinal = r.longOrNull()
            Keys.TURN_ITEMS_OMIT_LOCAL_VISIBLE -> omitted = r.boolean()
            Keys.PROJECTION -> projection = projection()
            else -> r.skip()
        }
    }

    private fun projection(): ThreadProjection {
        var thread: AppThread? = null
        val lists = ThreadProjection(PLACEHOLDER)
        r.members {
            when (it) {
                Keys.THREAD -> thread = RecordReader.thread(r)
                Keys.RUNS -> lists.runs = r.list { RecordReader.run(r) }
                Keys.ATTEMPTS -> lists.attempts = r.list { RecordReader.attempt(r) }
                Keys.NODES -> lists.nodes = r.list { RecordReader.node(r) }
                Keys.SUBAGENTS -> lists.subagents = r.list { RecordReader.subagent(r) }
                Keys.PROVIDER_SESSIONS -> lists.providerSessions = r.list { RecordReader.session(r) }
                Keys.PROVIDER_THREADS -> lists.providerThreads = r.list { RecordReader.providerThread(r) }
                Keys.PROVIDER_TURNS -> lists.providerTurns = r.list { RecordReader.providerTurn(r) }
                Keys.RUNTIME_REQUESTS -> lists.runtimeRequests = r.list { RecordReader.request(r) }
                Keys.MESSAGES -> lists.messages = r.list { RecordReader.message(r) }
                Keys.CHECKPOINT_SCOPES -> lists.checkpointScopes = r.list { RecordReader.scope(r) }
                Keys.CHECKPOINTS -> lists.checkpoints = r.list { RecordReader.checkpoint(r) }
                Keys.CONTEXT_TRANSFERS -> lists.contextTransfers = r.list { RecordReader.transfer(r) }
                Keys.TURN_ITEMS -> lists.turnItems = known { ItemReader.item(r) }
                Keys.VISIBLE_TURN_ITEMS -> lists.visibleTurnItems = known { ItemReader.row(r) }
                Keys.UPDATED_AT -> lists.updatedAt = r.text()
                else -> r.skip()
            }
        }
        val of = thread ?: throw JsonScanException("a projection without its thread")
        return lists.copyFor(of)
    }

    private inline fun <T : Any> known(element: () -> T?): List<T> {
        val out = ArrayList<T>()
        r.elements { element()?.let(out::add) }
        return out
    }

    private fun ThreadProjection.copyFor(thread: AppThread) = ThreadProjection.build(thread) {
        work(runs, attempts, nodes, subagents)
        providers(providerSessions, providerThreads, providerTurns, contextTransfers)
        content(runtimeRequests, messages, checkpointScopes, checkpoints)
        timeline(turnItems, visibleTurnItems, updatedAt)
    }

    private companion object { val PLACEHOLDER = AppThread() }
}

private class ThreadItemReader(private val text: String) {
    private val probe = JsonReader(text)

    fun read(): ThreadStreamItem = when (val kind = probe.stringAhead(Keys.KIND) ?: probe.fail("a value without a kind")) {
        "event" -> EventReader(probe).read()
        "snapshot" -> ThreadStreamItem.Snapshot(DirectDecoder.threadSnapshot(text))
        else -> {
            probe.skip()
            probe.end()
            if (kind == "synchronized") ThreadStreamItem.Synchronized else ThreadStreamItem.Unknown(kind)
        }
    }
}

private class EventReader(private val r: JsonReader) {
    private var sequence = -1L
    private var type = ""
    private var threadId = ""
    private var occurredAt = ""
    private var cleanup = false
    private var payload: EventPayload? = null
    private var seen = false

    fun read(): ThreadStreamItem.Event {
        r.members {
            when (it) {
                Keys.SEQUENCE -> sequence = r.sequence()
                Keys.EVENT -> event()
                else -> r.skip()
            }
        }
        r.end()
        if (sequence < 0 || !seen) r.fail("an event without its sequence or content")
        return ThreadStreamItem.Event(sequence, type, payload ?: missing(), threadId, occurredAt, cleanup)
    }

    /** A known event must come whole; an unknown one may have anything, or nothing. */
    private fun missing(): EventPayload =
        if (type in ThreadDecoder.THREAD_EVENTS || type in KNOWN) r.fail("$type without a payload") else EventPayload.Other

    private fun event() {
        seen = true
        type = r.stringAhead(Keys.TYPE) ?: r.fail("an event without a type")
        r.members {
            when (it) {
                Keys.THREAD_ID -> threadId = r.text()
                Keys.OCCURRED_AT -> occurredAt = r.text()
                Keys.CLEANUP -> cleanup = r.boolean()
                Keys.PAYLOAD -> payload = payload()
                else -> r.skip()
            }
        }
    }

    private fun payload(): EventPayload = when (type) {
        "turn-item.updated" -> ItemReader.item(r)?.let(EventPayload::OfItem) ?: EventPayload.Other
        "message.updated" -> EventPayload.OfMessage(RecordReader.message(r))
        "run.created", "run.updated" -> EventPayload.OfRun(RecordReader.run(r))
        "run-attempt.created", "run-attempt.updated" -> EventPayload.OfAttempt(RecordReader.attempt(r))
        "node.updated" -> EventPayload.OfNode(RecordReader.node(r))
        "subagent.updated" -> EventPayload.OfSubagent(RecordReader.subagent(r))
        "runtime-request.updated" -> EventPayload.OfRequest(RecordReader.request(r))
        "provider-thread.updated" -> EventPayload.OfProviderThread(RecordReader.providerThread(r))
        "provider-turn.updated" -> EventPayload.OfProviderTurn(RecordReader.providerTurn(r))
        "provider-session.attached", "provider-session.updated" -> EventPayload.OfProviderSession(RecordReader.session(r))
        "checkpoint.captured" -> EventPayload.OfCheckpoint(RecordReader.checkpoint(r))
        "checkpoint-scope.created" -> EventPayload.OfCheckpointScope(RecordReader.scope(r))
        "context-transfer.created", "context-transfer.updated" -> EventPayload.OfContextTransfer(RecordReader.transfer(r))
        else -> small()
    }

    private fun small(): EventPayload {
        when (type) {
            "provider-session.detached" -> return detached()
            "thread.visit-recorded" -> return visit()
            "thread.pull-request-link-updated" -> return EventPayload.OfPullRequestLink(r.rawOrNull() ?: r.fail("no link"))
            in ThreadDecoder.THREAD_EVENTS -> return EventPayload.OfThread(RecordReader.thread(r))
        }
        r.skip()
        return if (type in ACTIVITY) EventPayload.Activity else EventPayload.Other
    }

    private fun detached(): EventPayload {
        var id = ""
        r.members { if (it == Keys.PROVIDER_SESSION_ID) id = r.text() else r.skip() }
        return EventPayload.SessionDetached(id)
    }

    private fun visit(): EventPayload {
        var at: String? = null
        var opens: RawJson? = null
        r.members {
            when (it) {
                Keys.LAST_VISITED_AT -> at = r.stringOrNull()
                Keys.OPENS -> opens = r.rawOrNull()
                else -> r.skip()
            }
        }
        return EventPayload.Visit(at, opens)
    }

    private companion object {
        val ACTIVITY = setOf("run.background-work-cancelled", "run.output-submitted", "plan.updated", "checkpoint.rollback-requested", "context-handoff.updated")

        val KNOWN = ACTIVITY + setOf(
            "turn-item.updated", "message.updated", "run.created", "run.updated", "run-attempt.created", "run-attempt.updated", "node.updated",
            "subagent.updated", "runtime-request.updated", "provider-thread.updated", "provider-turn.updated", "provider-session.attached",
            "provider-session.updated", "provider-session.detached", "checkpoint.captured", "checkpoint-scope.created",
            "context-transfer.created", "context-transfer.updated", "thread.visit-recorded", "thread.pull-request-link-updated",
        )
    }
}
