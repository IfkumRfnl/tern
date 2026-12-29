package dev.terncode.testing.outbox

import dev.terncode.testing.outbox.OutboxWorld.Companion.MAX_SENDS
import dev.terncode.testing.outbox.OutboxWorld.Companion.SETTLING
import dev.terncode.testing.outbox.OutboxWorld.Companion.WINDOW

/** Decision 011 for one command: what proves that it did not arrive, and what a refusal says. */
internal class ThirdRules(private val world: OutboxWorld) {
    /** 011.1: everything, or back to before the first send. A request that still waits was not answered, however little is shown. */
    fun proves(commandId: String, track: Track, facts: ThreadFacts): Boolean {
        if (world.submitted[commandId] !is SendMessage || facts.isComplete || track.sends == 0) return true
        return facts.oldestAt?.let { it < track.firstSentAtServer } == true
    }

    /** 011.2: only the receipt of a rejection, or a decision before anything was written, ends a command, and that only if it was sent once. */
    fun refused(commandId: String, track: Track, reply: Reply.Refused) {
        if (track.isDiscarded || isSettled(commandId)) return
        if (reply.kind == Refusal.PreviouslyRejected) receipts += commandId
        // A look-up before the refusal says nothing about what the server did meanwhile.
        track.wasKnownAbsent = track.isKnownAbsent
        // The receipt of a rejection is a look-up of its own kind: nothing was done, and nothing will be.
        track.isKnownAbsent = reply.kind == Refusal.PreviouslyRejected
        track.isUnseen = false
        track.absentOnConnection = -1
        track.threw = true
        val isFinal = reply.kind == Refusal.PreviouslyRejected || reply.kind == Refusal.BeforeAnything && track.sends == 1
        if (isFinal) track.wasRejected = true
        // After a crash the outbox may count a send that never happened, after a tap it may count on the next one: then it is a repeat.
        track.answered = isFinal && world.crashes == 0 && (track.retries == 0 || reply.kind == Refusal.PreviouslyRejected)
        val isVisible = world.shown[track.threadId]?.let { world.rules.effectIn(commandId, it) } == true && !world.server.isMissing(track.threadId)
        track.mayBeLost = !isFinal && !isVisible
    }

    /** The server said that it has a receipt of their rejection. */
    private val receipts = HashSet<String>()

    /**
     * Accepted, or seen in its thread (then it is forgotten, or its request is answered), or rejected by a receipt: a late refusal
     * of one of its sends takes nothing back, also after a restart. One that is called unknown is none of these.
     */
    private fun isSettled(commandId: String) = when (world.outbox.status(commandId)) {
        null, Status.Acked, Status.Confirmed, Status.AnsweredElsewhere -> true
        Status.Rejected -> commandId in receipts
        else -> false
    }

    /** It was looked for, nothing more is done by itself, and the user wants something else. It may wait for its half minute (011.6). */
    fun mayBePassed(track: Track): Boolean {
        if (!track.isUnseen) return false
        if (world.server.isMissing(track.threadId)) return true
        return track.overtaken || track.isPassable || track.sinceRetry >= MAX_SENDS || world.now - maxOf(if (world.crashes > 0) track.wantedAt else track.firstSentAt, track.retriedAt) > WINDOW
    }

    /** The user asked for the identical command, and the thread cannot be looked up. */
    fun needsNoLookUp(track: Track) = world.third && track.isTapped && world.threads.cannotBeLookedUp(track.threadId)

    /** 011.1 and 011.2: what was sent is taken back only when it is known that it did not arrive. */
    fun checkDiscard(commandId: String, track: Track, before: Status?) {
        if (track.sends == 0 || before == Status.AnsweredElsewhere || before == Status.Unreadable || track.isKnownAbsent) return
        world.fail("$commandId was taken back as $before, and it may have arrived (011.1)")
    }

    fun checkNotDelivered(commandId: String, track: Track) {
        val age = world.now - track.lastSentAt
        if (track.sends > 0 && age < SETTLING) world.fail("$commandId is called not delivered $age ms after its last send (011.6)")
    }

    fun checkRejected(commandId: String, track: Track) {
        if (!track.wasRejected) world.fail("$commandId is called rejected, and no refusal was final (011.2)")
        if (track.accepted && !track.mayHaveForgotten) world.fail("$commandId is called rejected, and it was accepted (011.2)")
        val isVisible = world.submitted[commandId] is SendMessage && world.shown[track.threadId]?.let { world.rules.effectIn(commandId, it) } == true
        if (isVisible) world.fail("$commandId is called rejected, and it is in its thread (011.2)")
    }

    /** Where a message that the client cannot see may stay. */
    fun mayStayOpen(commandId: String, track: Track, status: Status?): Boolean {
        if (!world.third || world.submitted[commandId] !is SendMessage) return false
        val shown = world.shown[track.threadId] ?: return false
        if (world.rules.effectIn(commandId, shown)) return false
        // After a crash the outbox may count a send that never happened, and its window must reach further.
        val isProven = track.isKnownAbsent && track.provenOn == world.connection && (world.crashes == 0 || shown.isComplete)
        return status == Status.Unknown && !isProven || status == Status.Acked && !shown.isComplete
    }
}
