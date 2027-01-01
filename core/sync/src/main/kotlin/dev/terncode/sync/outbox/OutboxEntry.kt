package dev.terncode.sync.outbox

import dev.terncode.sync.outbox.OutboxStatus.InFlight
import dev.terncode.sync.outbox.OutboxStatus.NotDelivered
import dev.terncode.sync.outbox.OutboxStatus.Queued
import dev.terncode.sync.outbox.OutboxStatus.Rejected
import dev.terncode.sync.outbox.OutboxStatus.Unknown

/**
 * One command and how far it got. Not changed once it is in the book: [with] makes the next one. [sends] and [firstSentAt]
 * count from the last Retry, [total] from the beginning.
 */
internal class OutboxEntry(var command: OutboxCommand, val effect: Effect, val isUrgent: Boolean, var status: OutboxStatus) : Cloneable {
    val id: String get() = command.commandId

    /** Its place in the order: of the submission, or of the user's tap on one that had waited too long. */
    var place = 0L

    /** When the user wanted it, or tapped. */
    var since = 0L
    var sends = 0
    var firstSentAt = 0L
    var lastSentAt = 0L

    /** When the user pressed Retry, 0 if they did not: the clock starts there. */
    var retriedAt = 0L

    /** How often in its life. A send that was stored and then did not happen counts. */
    var total = 0

    /** The user sent something else in the thread while this one was uncertain, or something behind it went out. */
    var overtaken = false

    var ackSequence = 0L
    var message = ""

    /** The server has a receipt that says that it was rejected: nothing has to be looked up any more. */
    var wasRejectedBefore = false

    // Not kept: after a start no socket is the one it was sent on, a fresh look-up tells as much, and the process has another clock.

    /** The same moments by the clock of this process, which is not set. */
    var sinceElapsed = NEVER
    var firstElapsed = NEVER
    var lastElapsed = NEVER
    var retriedElapsed = NEVER

    /** The connection of the last send or refusal, until a look-up that counts. */
    var sentOn = NOWHERE

    /** Looked for after the last send and the last refusal, on this connection, and not there. */
    var isProvenAbsent = false

    /** The request was seen waiting, so its absence means something. */
    var seenPending = false

    /** Its reply is not waited for any longer: there was one, or it was said that it is overdue. */
    var isReplyOver = false

    /** Of one that is not urgent: how often in a row it was refused, or could not be sent, and until when it pauses after that. */
    var refusals = 0
    var failures = 0
    var pausedUntil = NEVER

    val everSent: Boolean get() = total > 0

    val isUnresolved: Boolean get() = status == Queued || status == InFlight || status == Unknown

    /**
     * A look-up can tell something about it: it may be there, or the user cannot take it back without one. What is not
     * urgent needs none: the identical command goes again until the server answers, and the server does it once.
     */
    val isUncertain: Boolean get() = isUrgent && (status == Unknown || (status == Rejected && !isProvenAbsent && !wasRejectedBefore))

    fun with(change: OutboxEntry.() -> Unit): OutboxEntry = (clone() as OutboxEntry).apply(change)

    /** An answer, an approval or a Stop, also when the clock was set back: nobody knows how old it is (docs/decisions/011.13). */
    fun isTooOld(now: Moment) = isUrgent && status == Queued && (age(now) > WINDOW || now.wall < since)

    fun age(now: Moment) = now.after(since, sinceElapsed)

    fun sentAge(now: Moment) = now.after(lastSentAt, lastElapsed)

    fun retriedAge(now: Moment) = now.after(retriedAt, retriedElapsed)

    /** Of the two minutes. */
    fun clockAge(now: Moment) = if (retriedAt > 0) retriedAge(now) else now.after(firstSentAt, firstElapsed)

    private fun isFromLater(now: Moment) = (if (retriedAt > 0) retriedAt else firstSentAt) > now.wall

    /** An urgent one: within the three sends and two minutes, and nothing else was sent meanwhile. */
    fun mayGoAgain(now: Moment) = !overtaken && sends < MAX_SENDS && clockAge(now) <= WINDOW && !isFromLater(now)

    /** One that is not urgent: as T3's `threadOutboxRetryDelayMs`, one second after the first failure and sixteen at the most. */
    fun pause(now: Moment) {
        pausedUntil = now.elapsed + (FIRST_PAUSE shl minOf(failures, 4))
        failures++
    }

    fun endPause() {
        pausedUntil = NEVER
        failures = 0
    }

    fun pauseLeft(now: Moment): Long = if (pausedUntil == NEVER) 0 else maxOf(pausedUntil - now.elapsed, 0)

    /** Also a receipt that is not urgent can be the command that makes the thread, if whoever built it did not say so. */
    val makesThread: Boolean get() = effect == Effect.Create || (effect == Effect.Receipt && !isUrgent)

    /** Retry was pressed and nothing could be sent since. */
    val isRetryWaiting: Boolean get() = status == Unknown && retriedAt > 0 && sends == 0

    fun item(canDiscard: Boolean): OutboxItem {
        // Nothing in a thread shows that such a command was done, so a look-up has proven nothing.
        val isUnseeable = effect == Effect.Receipt && status == NotDelivered
        val isOpen = status == Unknown || (isUrgent && status == Rejected && !wasRejectedBefore)
        val mayHaveArrived = isUnseeable || (canDiscard && !isProvenAbsent && isOpen)
        return OutboxItem(command, status, message.takeIf { status == Rejected }, canDiscard, mayHaveArrived)
    }

    companion object {
        /** Of an urgent one: the first send and two repeats (docs/decisions/006.7). Of any other: so many refusals in a row are a no. */
        const val MAX_SENDS = 3
        private const val FIRST_PAUSE = 1_000L
        const val WINDOW = 120_000L
        const val DAY = 86_400_000L

        /** Nothing is called not delivered before that long after its last send (docs/decisions/011.6). */
        const val SETTLING = 30_000L
        const val NOWHERE = -1
        const val NEVER = Moment.NEVER
    }
}

/** Now, by the clock that is kept and by the one of this process: the first can be set, the second says nothing after a restart. */
internal class Moment(val wall: Long, val elapsed: Long) {
    /** How long ago that was: by the clock of the process if it was in this one. */
    fun after(wall: Long, elapsed: Long): Long = if (elapsed == NEVER) this.wall - wall else this.elapsed - elapsed

    companion object { const val NEVER = Long.MIN_VALUE }
}

internal val OutboxPorts.now: Moment get() = Moment(nowMillis(), elapsedMillis())
