package dev.terncode.sync.thread

import dev.terncode.protocol.model.RequestStatus
import dev.terncode.protocol.model.RuntimeRequest
import dev.terncode.protocol.model.UserMessageItem
import dev.terncode.sync.outbox.ThreadFacts

/** What a thread says about the user's commands. A window is gone through once; what an event of the stream costs does not depend on it. */
internal class ThreadReach(private val session: ThreadSession) : ThreadFacts {
    /** Messages that were seen, in what is no longer shown too. */
    private val seen = HashSet<String>()
    private var installs = -1
    private var start: ThreadHistory? = null

    private fun refresh() {
        val history = session.state.history
        if (installs == session.installs && start?.historyCursor == history.historyCursor) return
        installs = session.installs
        start = history
        val data = session.state.data ?: return
        for (row in data.rows) (row.item as? UserMessageItem)?.let { seen += it.messageId }
        for (item in data.items) if (item is UserMessageItem) seen += item.messageId
        for (run in data.records.runs) run.userMessageId?.let { seen += it }
    }

    override val sequence: Long get() = session.cursor

    /** Messages that arrive are records; the window's are in their rows, and a run names the one that began it. */
    override fun hasMessage(messageId: String): Boolean {
        if (session.reducer.record(RecordKind.Message, messageId) != null) return true
        refresh()
        return messageId in seen
    }

    override fun isPending(requestId: String) = (session.reducer.record(RecordKind.Request, requestId) as RuntimeRequest?)?.status == RequestStatus.Pending
}
