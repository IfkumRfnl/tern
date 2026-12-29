package dev.terncode.sync.outbox

import dev.terncode.sync.cut
import dev.terncode.sync.outbox.OutboxStatus.Acked
import dev.terncode.sync.outbox.OutboxStatus.AnsweredElsewhere
import dev.terncode.sync.outbox.OutboxStatus.InFlight
import dev.terncode.sync.outbox.OutboxStatus.NotDelivered
import dev.terncode.sync.outbox.OutboxStatus.Queued
import dev.terncode.sync.outbox.OutboxStatus.Rejected
import dev.terncode.sync.outbox.OutboxStatus.Unknown

/** How a command ends: by what its thread shows and by what the server answers. Sends nothing. */
internal class OutboxEnds(private val book: OutboxBook) {
    /** With their threads. */
    private val confirmed = LinkedHashMap<String, String>()

    fun isConfirmed(commandId: String) = commandId in confirmed

    fun finish(entry: OutboxEntry) {
        book.finish(entry)
        confirmed[entry.id] = entry.command.threadId
        if (confirmed.size > KEEP_CONFIRMED) confirmed.remove(confirmed.keys.first())
    }

    /** A receipt is final. If its effect was never looked at, it is not worth keeping for ever. */
    fun forgetIfOld(entry: OutboxEntry, now: Moment) {
        if (entry.status == Acked && entry.sentAge(now) > OutboxEntry.DAY) finish(entry)
    }

    fun isPending(entry: OutboxEntry, lane: OutboxLane): Boolean {
        val effect = entry.effect
        return effect is Effect.Request && lane.facts?.isPending(effect.requestId) == true
    }

    /** The thread shows [facts]: a look-up of its own if [complete]. */
    fun confirm(lane: OutboxLane, facts: ThreadFacts, complete: Boolean) {
        for (entry in lane.entries.toList()) when (val effect = entry.effect) {
            Effect.Message -> if (entry.status in MAY_BE_THERE && isDone(entry, facts)) finish(entry)
            // It was made under an id of ours, so whoever asked for it: us. Also when the answer was that it is there already.
            Effect.Create -> if (entry.status in MAY_BE_THERE) finish(entry)
            is Effect.Request -> if (facts.isPending(effect.requestId)) {
                if (!entry.seenPending) book.note(entry.with { seenPending = true })
            } else answered(entry, isKnown = complete || entry.seenPending)
            Effect.Receipt -> Unit
        }
    }

    /** The request of [entry] does not wait. One that is not there yet looks the same: [isKnown] tells. */
    private fun answered(entry: OutboxEntry, isKnown: Boolean) {
        if (entry.status == Acked) finish(entry)
        else if (isKnown && (entry.status == Queued || entry.status == Unknown || entry.status == NotDelivered || isRefusedAnswer(entry))) {
            book.happened(entry.with { status = AnsweredElsewhere; isTapped = false })
        }
    }

    /** That its request is over is all that will ever be known of it. A receipt of the rejection says more. */
    private fun isRefusedAnswer(entry: OutboxEntry) = entry.status == Rejected && !entry.wasRejectedBefore

    private fun isDone(entry: OutboxEntry, facts: ThreadFacts): Boolean = when (val effect = entry.effect) {
        // A message can have been paged out of the window since, but then the thread has applied what the receipt names.
        Effect.Message -> facts.hasMessage(checkNotNull(entry.command.messageId)) || (entry.status == Acked && entry.ackSequence > 0 && facts.sequence >= entry.ackSequence)
        is Effect.Request -> entry.status == Acked && !facts.isPending(effect.requestId)
        Effect.Create -> true
        Effect.Receipt -> entry.status == Acked
    }

    // What was looked for and is not there

    /**
     * Whoever was looked for after its last send and refusal, and as far back as it must be. Asked anew whenever something
     * is known of the thread: another window proves what it shows, and no more.
     */
    fun prove(lane: OutboxLane, isLookedUp: (OutboxEntry) -> Boolean) {
        for (entry in lane.entries.toList()) {
            if ((entry.status != Unknown && entry.status != Rejected) || !isLookedUp(entry)) continue
            val isProven = provesAbsence(entry, lane)
            if (isProven != entry.isProvenAbsent) book.note(entry.with { isProvenAbsent = isProven })
        }
    }

    /** What was found on a connection that is gone proves nothing on the next: what was on its way can have come since. */
    fun forgetProofs(lane: OutboxLane) {
        for (entry in lane.entries.toList()) if (entry.isProvenAbsent) book.note(entry.with { isProvenAbsent = false })
    }

    /** It is not among what the thread shows; whether that says anything. */
    private fun provesAbsence(entry: OutboxEntry, lane: OutboxLane): Boolean {
        if (lane.isGone) return true
        val facts = lane.facts ?: return false
        return when (val effect = entry.effect) {
            // The newest rows only, or all of them without what a rollback took away: no proof (docs/decisions/011.1).
            Effect.Message -> facts.showsAllSince(entry.firstServerAt.takeIf { it > 0 }) && (facts.rollback.isEmpty() || facts.rollback == entry.firstRollback)
            // Requests that wait are always all there.
            is Effect.Request -> facts.isPending(effect.requestId)
            // Its thread is there, so it is done.
            Effect.Create -> false
            // Nothing shows it, however far one looks: it ends with its two minutes, as "not confirmed".
            Effect.Receipt -> true
        }
    }

    /** The thread is not there. For what was acknowledged the receipt is the proof, and there is nothing left to see. */
    fun gone(lane: OutboxLane) {
        for (entry in lane.entries.toList()) if (entry.status == Acked) finish(entry)
    }

    // What the server answers

    fun replied(entry: OutboxEntry, lane: OutboxLane, reply: OutboxReply, connection: Int) {
        when (reply) {
            is OutboxReply.Accepted -> accepted(entry, lane, reply.sequence)
            is OutboxReply.Refused -> refused(entry, reply, connection)
        }
    }

    private val OutboxEntry.isAwaitingReply get() = status == InFlight || status == Unknown || status == NotDelivered || status == Rejected

    private fun accepted(entry: OutboxEntry, lane: OutboxLane, sequence: Long) {
        if (entry.status == AnsweredElsewhere) return finish(entry)
        if (!entry.isAwaitingReply) return
        val acked = entry.with {
            status = Acked
            ackSequence = sequence
            isTapped = false
        }
        // Also when that is its end: a receipt must not be forgotten between two steps.
        book.happened(acked)
        val facts = lane.facts
        if (lane.isGone || entry.effect == Effect.Receipt || entry.effect == Effect.Create || (facts != null && isDone(acked, facts))) finish(acked)
        if (entry.makesThread) book.changeLane(lane) { isGone = false }
    }

    /**
     * Only two refusals are the end of a command: that this very command was rejected before, and one that is decided
     * before anything is written, if it can only be about the first send. After any other it may have been done (T3
     * wraps what fails after the commit in the same error), so it is looked up and goes again as it is.
     */
    private fun refused(entry: OutboxEntry, refusal: OutboxReply.Refused, connection: Int) {
        if (!entry.isAwaitingReply) return contradicted(entry.command.threadId, refusal)
        // A late answer to an earlier send. The receipt is the last word.
        if (entry.status == Rejected && entry.wasRejectedBefore && refusal.kind != RefusalKind.PreviouslyRejected) return
        val isFinal = refusal.kind == RefusalKind.PreviouslyRejected || (refusal.kind == RefusalKind.BeforeAnything && entry.total == 1)
        book.happened(
            entry.with {
                // A Retry that waits for its look-up does not go back to "not delivered" any more.
                if (!isFinal && isRetryWaiting) sends = 1
                status = if (isFinal) Rejected else Unknown
                wasRejectedBefore = refusal.kind == RefusalKind.PreviouslyRejected
                // "Was rejected before" does not say why: the answer before it did.
                if (refusal.kind != RefusalKind.PreviouslyRejected || message.isEmpty()) message = cut(refusal.message, OutboxLimits.REFUSAL)
                isTapped = isTapped && !isFinal
                // What was looked at before it says nothing about what the server did meanwhile.
                sentOn = connection
                isProvenAbsent = false
                isReplyOver = true
            },
        )
    }

    /** A late no to a command that is over. It changes nothing for that one; before anything else goes out in its thread, it is looked at again. */
    fun contradicted(threadId: String, refusal: OutboxReply.Refused) {
        if (refusal.kind != RefusalKind.PreviouslyRejected) book.lane(threadId).mustLook = true
    }

    fun repliedLate(commandId: String, reply: OutboxReply) {
        val threadId = confirmed[commandId] ?: return
        if (reply is OutboxReply.Refused) contradicted(threadId, reply)
    }

    companion object {
        private const val KEEP_CONFIRMED = 256
        val MAY_BE_THERE = setOf(InFlight, Acked, Unknown, NotDelivered, Rejected)
    }
}
