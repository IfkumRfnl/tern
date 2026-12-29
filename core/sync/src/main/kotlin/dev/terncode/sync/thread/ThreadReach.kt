package dev.terncode.sync.thread

import dev.terncode.protocol.model.ErrorItem
import dev.terncode.protocol.model.HistoryPage
import dev.terncode.protocol.model.InterruptRequestItem
import dev.terncode.protocol.model.RequestStatus
import dev.terncode.protocol.model.Run
import dev.terncode.protocol.model.RunStatus
import dev.terncode.protocol.model.RuntimeRequest
import dev.terncode.protocol.model.TimelineRow
import dev.terncode.protocol.model.TurnItem
import dev.terncode.protocol.model.UserMessageItem
import dev.terncode.protocol.model.Visibility
import dev.terncode.sync.list.Chunked
import dev.terncode.sync.outbox.ThreadFacts
import java.time.Instant
import java.time.format.DateTimeParseException

/**
 * What a thread says about the user's messages: which are there, and how far back that can be told (docs/decisions/011.1).
 * A server that pages shows the newest rows, so absence proves something only if a row is there that is older than the
 * message would be, or the history is there from its beginning. Pages are read for this alone and not shown.
 *
 * The window and the pages are gone through once each; what an event of the stream costs does not depend on them.
 */
internal class ThreadReach(private val threadId: String, private val session: ThreadSession) : ThreadFacts {
    /** Messages that were seen, in what is no longer shown too. */
    private val seen = HashSet<String>()

    /** When the rows were made and changed last that tell how far back it reaches: the first of them. */
    private var oldest = NEVER_PAST

    private var installs = -1
    private var start: ThreadHistory? = null

    /** Where the next page begins. Null: the history is known from its beginning. */
    private var cursor: String? = null

    private var runs: Chunked<*>? = null
    private var rolledBackAt = NEVER

    /** The window is another one than the last time: what was read before it is kept, what it proved is not. */
    private fun refresh() {
        val history = session.state.history
        val known = start
        if (known != null && installs == session.installs && known.historyCursor == history.historyCursor && known.hasMoreHistory == history.hasMoreHistory) return
        installs = session.installs
        start = history
        // Without a cursor there is nothing to ask for, and more all the same.
        cursor = if (history.isPartial) history.historyCursor.orEmpty() else null
        oldest = NEVER_PAST
        val data = session.state.data ?: return
        for (row in data.rows) read(row)
        for (item in data.items) if (item is UserMessageItem) seen += item.messageId
        for (run in data.records.runs) run.userMessageId?.let { seen += it }
    }

    /** What to ask the next page with. Null: there is none. */
    fun nextPage(): String? {
        refresh()
        return cursor?.ifEmpty { null }
    }

    /** The page for [asked] came. False: it does not lead on. */
    fun add(asked: String, page: HistoryPage): Boolean {
        refresh()
        val isNext = asked == cursor
        for (row in page.items) read(row, isNext)
        // The window is another one meanwhile, and this is not what is before it.
        if (!isNext) return true
        val next = if (page.hasMoreHistory) page.nextCursor else null
        if (page.hasMoreHistory && (next == null || next == asked)) return false
        cursor = next
        return true
    }

    /**
     * A message that comes in later than a row was made stands after it. T3 gives a row the place behind the last one of its
     * run, a run's number times a million (`TurnItemPositionStore.ts`; the orchestrator's own numbers are replaced,
     * `EventSink.ts` normalizeEvents), and rows that are of no run the places before all runs. A message is of the run that is
     * active when it comes, or of a later one: one that waited gets a number behind all runs that began meanwhile
     * (`Orchestrator.ts` startQueuedRun), and the row of one that waits is not shown. So the row alone tells, whatever runs
     * the window sends, as long as its run began, which the row of an error does not say (failQueuedRunStart).
     *
     * Rows of other threads are older than this one. Interrupt requests come with a page they do not belong to
     * (`threadHistoryPaging.ts` missingInterruptRequests), and say nothing about how far it reaches.
     */
    private fun read(row: TimelineRow, reaches: Boolean = true) {
        val item = row.item
        if (item is UserMessageItem) seen += item.messageId
        if (reaches && row.visibility == Visibility.Local && row.sourceThreadId == threadId && item !is InterruptRequestItem && item !is ErrorItem) {
            latest(item)?.let { oldest = minOf(oldest, it) }
        }
    }

    private fun latest(item: TurnItem): Long? = listOfNotNull(item.startedAt, item.completedAt, item.updatedAt).mapNotNull(::millis).maxOrNull()

    private fun millis(time: String): Long? = if (time.isEmpty()) null else try {
        Instant.parse(time).toEpochMilli()
    } catch (_: DateTimeParseException) {
        // Nothing is known of it, so it proves nothing.
        NEVER_PAST
    }

    // ThreadFacts

    override val sequence: Long get() = session.cursor

    /** Messages that arrive are records; the window's and the pages' are in their rows, and a run names the one that began it. */
    override fun hasMessage(messageId: String): Boolean {
        if (session.reducer.record(RecordKind.Message, messageId) != null) return true
        refresh()
        return messageId in seen
    }

    override fun isPending(requestId: String) = (session.reducer.record(RecordKind.Request, requestId) as RuntimeRequest?)?.status == RequestStatus.Pending

    override val rollback: String get() = session.state.data?.thread?.rollbackRequestId.orEmpty()

    override fun showsAllSince(serverMillis: Long?): Boolean {
        refresh()
        if (isRolledBackSince(serverMillis)) return false
        if (cursor == null) return true
        return serverMillis != null && oldest < serverMillis
    }

    /** What a rollback takes away is in no history, so not even a whole one proves anything then. Runs change seldom. */
    private fun isRolledBackSince(serverMillis: Long?): Boolean {
        val now = session.state.data?.records?.get(RecordKind.Run)
        if (now !== runs) {
            runs = now
            rolledBackAt = session.state.data?.records?.runs?.filter { it.status == RunStatus.RolledBack }?.maxOfOrNull(::endOf) ?: NEVER
        }
        return rolledBackAt != NEVER && (serverMillis == null || rolledBackAt >= serverMillis)
    }

    private fun endOf(run: Run): Long = run.completedAt?.let(::millis) ?: NEVER_PAST

    private companion object {
        const val NEVER = Long.MIN_VALUE
        const val NEVER_PAST = Long.MAX_VALUE
    }
}
