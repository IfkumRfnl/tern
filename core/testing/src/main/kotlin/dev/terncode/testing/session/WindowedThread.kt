package dev.terncode.testing.session

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * A thread of user messages as a server sends it that pages (`threadHistoryPaging.ts`): a snapshot has the newest [window]
 * rows and the messages of those rows; the rows before them come in pages of as many, and a page has rows only. A client that
 * missed more than 128 events gets a snapshot (`ws.ts` `THREAD_RESUME_MAX_REPLAY_EVENTS`).
 *
 * Positions are those of T3: a row has its run's number times a million and its place in the run (`TurnItemPositionStore.ts`,
 * applied by `EventSink.ts` normalizeEvents to whatever the orchestrator asked for; recorded as 1000001, 10000009). A run has
 * [STEPS] messages here: the one that began it and steers. A snapshot has the runs of its rows and the last one, no others.
 */
class WindowedThread(private val id: String, private val window: Int) : ServerThread("") {
    private class Row(val n: Int, val messageId: String, val at: String) {
        val run get() = (n - 1) / STEPS + 1
        val step get() = (n - 1) % STEPS
        val ordinal get() = run * 1_000_000L + step + 1
    }

    private val rows = ArrayList<Row>()
    private val events = ArrayList<Pair<Long, String>>()
    private var sequence = 100L
    private var lastCursor: String? = null

    /** Whether pages can be had. */
    var hasPages = true

    /** A message arrives at [at] by the server's clock. Returns the events. */
    fun add(messageId: String, at: Long): List<String> {
        val row = Row(rows.size + 1, messageId, TIME.format(Instant.ofEpochMilli(at))).also { rows += it }
        return listOf(event("message.updated", message(row), row.at), event("turn-item.updated", item(row), row.at))
    }

    private fun event(type: String, payload: String, at: String): String {
        sequence++
        val text = """{"kind":"event","sequence":$sequence,"event":{"id":"event-$sequence","threadId":"$id","occurredAt":"$at","type":"$type","payload":$payload}}"""
        events += sequence to text
        return text
    }

    override fun since(sequence: Long?): List<String> {
        val missed = if (sequence == null) null else events.filter { it.first > sequence }.map { it.second }
        return missed?.takeIf { it.size <= MAX_REPLAY } ?: listOf(snapshot())
    }

    private fun snapshot(): String {
        val from = maxOf(0, rows.size - window)
        val shown = rows.drop(from)
        val projection = listOf(
            """"thread":${thread()}""", """"runs":[${runs(shown)}]""", """"messages":[${shown.joinToString(",", transform = ::message)}]""",
            """"turnItems":[${shown.joinToString(",", transform = ::item)}]""", """"visibleTurnItems":[${timeline(shown)}]""", """"updatedAt":"${time()}"""",
        ) + EMPTY.map { """"$it":[]""" }
        return """{"kind":"snapshot","snapshotSequence":$sequence,"projection":{${projection.joinToString(",")}},${paging(from, "historyCursor")},"latestLocalTurnOrdinal":${rows.lastOrNull()?.ordinal}}"""
    }

    private fun paging(from: Int, name: String) = """"$name":${if (from > 0) "\"cursor-$from\"" else "null"},"hasMoreHistory":${from > 0}"""

    override fun page(cursor: String?): String? {
        val to = (cursor ?: lastCursor ?: "cursor-${maxOf(0, rows.size - window)}").removePrefix("cursor-").toInt()
        if (!hasPages || to <= 0) return null
        val from = maxOf(0, to - window)
        lastCursor = "cursor-$from"
        return """{"snapshotSequence":$sequence,"items":[${timeline(rows.subList(from, to))}],${paging(from, "nextCursor")}}"""
    }

    private fun time() = rows.lastOrNull()?.at ?: START

    private fun timeline(shown: List<Row>) = shown.withIndex().joinToString(",") { (i, row) ->
        """{"position":$i,"visibility":"local","sourceThreadId":"$id","sourceItemId":"item-${row.n}","item":${item(row)}}"""
    }

    private fun item(row: Row) =
        """{"id":"item-${row.n}","threadId":"$id","runId":"run-${row.run}","nodeId":null,"providerThreadId":null,"providerTurnId":null,"nativeItemRef":null,"parentItemId":null,""" +
            """"ordinal":${row.ordinal},"status":"completed","title":null,"startedAt":"${row.at}","completedAt":"${row.at}","updatedAt":"${row.at}","createdBy":"user",""" +
            """"creationSource":"web","type":"user_message","messageId":"${row.messageId}","inputIntent":"${if (row.step == 0) "turn_start" else "steer"}","text":"Text ${row.n}","attachments":[]}"""

    private fun message(row: Row) =
        """{"createdBy":"user","creationSource":"web","id":"${row.messageId}","threadId":"$id","runId":"run-${row.run}","nodeId":null,"role":"user","text":"Text ${row.n}",""" +
            """"attachments":[],"streaming":false,"createdAt":"${row.at}","updatedAt":"${row.at}"}"""

    private fun runs(shown: List<Row>) = (shown.map { it.run } + (rows.lastOrNull()?.run ?: 1)).distinct().joinToString(",", transform = ::run)

    private fun run(number: Int): String {
        val first = rows.firstOrNull { it.run == number }
        val at = first?.at ?: START
        return """{"id":"run-$number","threadId":"$id","ordinal":$number,"providerInstanceId":"ternFake","modelSelection":$MODEL,"providerThreadId":null,""" +
            """"userMessageId":"${first?.messageId ?: "message-1"}","rootNodeId":null,"activeAttemptId":null,"status":"completed","requestedAt":"$at","startedAt":"$at",""" +
            """"completedAt":"$at","checkpointId":null,"contextHandoffId":null}"""
    }

    private fun thread() =
        """{"createdBy":"user","creationSource":"web","id":"$id","projectId":"project-1","title":"A long thread","providerInstanceId":"ternFake","modelSelection":$MODEL,""" +
            """"runtimeMode":"approval-required","interactionMode":"default","branch":"main","worktreePath":null,"activeProviderThreadId":null,""" +
            """"lineage":{"parentThreadId":null,"relationshipToParent":null,"rootThreadId":"$id"},"forkedFrom":null,"createdAt":"$START","updatedAt":"${time()}",""" +
            """"archivedAt":null,"settledOverride":null,"settledAt":null,"lastVisitedAt":null,"deletedAt":null}"""

    private companion object {
        const val MAX_REPLAY = 128
        const val STEPS = 3
        const val START = "2025-06-01T00:00:00.000Z"
        const val MODEL = """{"instanceId":"ternFake","model":"tern-fast","options":[]}"""
        val EMPTY = listOf(
            "attempts", "nodes", "subagents", "providerSessions", "providerThreads", "providerTurns", "runtimeRequests", "plans", "checkpointScopes", "checkpoints",
            "contextHandoffs", "contextTransfers",
        )
        val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)
    }
}

/** Others write [count] messages, [step] apart, the first at [from] by the server's clock; every stream that is served brings them. */
internal fun SessionWorld.flood(threadId: String, count: Int, from: Long = clock.serverMillis() + 10, step: Long = 10) {
    val thread = threads.getValue(threadId) as WindowedThread
    for (n in 0 until count) deliver(threadId, thread.add("message-other-$from-$n", from + n * step))
}

/** The message of a command arrives now. */
internal fun SessionWorld.arrives(threadId: String, messageId: String) =
    deliver(threadId, (threads.getValue(threadId) as WindowedThread).add(messageId, clock.serverMillis()))

private fun SessionWorld.deliver(threadId: String, values: List<String>) {
    for (stream in openStreams.filter { it.isServed && it.threadId == threadId }) if (!stream.isCancelled) stream.sink.received(values)
}
