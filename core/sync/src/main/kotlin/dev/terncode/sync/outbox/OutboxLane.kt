package dev.terncode.sync.outbox

import java.util.Collections

/** The commands of one thread, in their order, and what is known of the thread on the present socket. */
internal class OutboxLane(val threadId: String) {
    val entries = ArrayList<OutboxEntry>()

    /** What the thread shows; null while its stream is not caught up. */
    var facts: ThreadFacts? = null

    /** The server has no such thread. */
    var isGone = false

    /** The server answers, and does not let this thread be followed. */
    var isBarred = false

    /** Nothing goes out before the next look-up, unless there can be none. */
    var mustLook = false

    /** Since when every look-up of the stream, and every page of its history, has failed. */
    private var streamFails = NEVER
    private var pagesFail = NEVER

    /** So long that nobody can be asked to wait for it. */
    private var failsTooLong = false

    /** The first look-up of this connection, by the clock of the process. */
    var lookedAt = NEVER
        private set

    /** Looked up as far back as this connection does it, and that proved nothing. */
    var isExhausted = false

    private var items: List<OutboxItem>? = null

    val isLookedUp: Boolean get() = facts != null || isGone

    /** The user may go on without knowing: it can be looked up neither now nor, as far as one can tell, soon (docs/decisions/011.3). */
    val cannotLook: Boolean get() = isBarred || failsTooLong

    fun forgetThread() {
        facts = null
        isGone = false
    }

    /** A look-up that worked, of the stream. */
    fun lookedUp(now: Long) {
        if (lookedAt == NEVER) lookedAt = now
        isExhausted = false
        mustLook = false
        isBarred = false
        streamFails = NEVER
        if (pagesFail == NEVER) failsTooLong = false
    }

    fun pageCame() {
        pagesFail = NEVER
        if (streamFails == NEVER) failsTooLong = false
    }

    /** The socket is gone: what was found or failed on it says nothing about the next. */
    fun forgetConnection() {
        lookedAt = NEVER
        isBarred = false
        streamFails = NEVER
        pagesFail = NEVER
        failsTooLong = false
    }

    fun streamFailed(since: Long, now: Long) {
        streamFails = first(streamFails, since, now)
        if (now - streamFails >= FAILING) failsTooLong = true
    }

    fun pageFailed(now: Long) {
        pagesFail = first(pagesFail, now, now)
        if (now - pagesFail >= FAILING) failsTooLong = true
    }

    /** A clock that went back starts it again. */
    private fun first(before: Long, since: Long, now: Long) = if (before == NEVER || before > now) since else minOf(before, since)

    /**
     * Whether the user may take [entry] back. What was sent may have arrived: it needs a look-up after its last send and
     * refusal that reaches back past its first send, or a thread that cannot be looked up. What was refused is let go also
     * when looking further would tell nothing, and at once when the server has a receipt of the rejection.
     */
    fun canDiscard(entry: OutboxEntry): Boolean = when (entry.status) {
        OutboxStatus.Queued, OutboxStatus.NotDelivered, OutboxStatus.AnsweredElsewhere, OutboxStatus.NotSent, OutboxStatus.Unreadable -> true
        OutboxStatus.Rejected -> entry.isProvenAbsent || entry.wasRejectedBefore || cannotLook || isGoneFor(entry) || isExhaustedFor(entry)
        OutboxStatus.Unknown -> cannotLook || isGoneFor(entry)
        OutboxStatus.InFlight, OutboxStatus.Acked, OutboxStatus.Confirmed -> false
    }

    /** It is gone, and was looked for after the entry's last send and refusal. */
    private fun isGoneFor(entry: OutboxEntry) = isGone && entry.sentOn == OutboxEntry.NOWHERE

    private fun isExhaustedFor(entry: OutboxEntry) = isExhausted && facts != null && entry.sentOn == OutboxEntry.NOWHERE

    fun changed() {
        items = null
    }

    /** Built once for each change; never changed. */
    fun items(): List<OutboxItem> = items ?: Collections.unmodifiableList(entries.map { it.item(canDiscard(it)) }).also { items = it }

    private companion object {
        const val NEVER = Long.MIN_VALUE
        const val FAILING = 30_000L
    }
}
