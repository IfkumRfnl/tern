package dev.terncode.sync.outbox

import dev.terncode.sync.outbox.OutboxEntry.Companion.NOWHERE
import dev.terncode.sync.outbox.OutboxEntry.Companion.SETTLING
import dev.terncode.sync.outbox.OutboxEntry.Companion.WINDOW
import dev.terncode.sync.outbox.OutboxStatus.Acked
import dev.terncode.sync.outbox.OutboxStatus.AnsweredElsewhere
import dev.terncode.sync.outbox.OutboxStatus.InFlight
import dev.terncode.sync.outbox.OutboxStatus.NotDelivered
import dev.terncode.sync.outbox.OutboxStatus.NotSent
import dev.terncode.sync.outbox.OutboxStatus.Queued
import dev.terncode.sync.outbox.OutboxStatus.Rejected
import dev.terncode.sync.outbox.OutboxStatus.Unknown

/** What goes out, and what grows old: one command of a thread at a time, in order. */
internal class OutboxPump(private val ports: OutboxPorts, private val book: OutboxBook, private val ends: OutboxEnds, private val guarded: (String, () -> Unit) -> Boolean) {
    var isConnected = false
        private set
    var connection = 0
        private set

    /** What failed while the machine was not there says nothing about it now (T3's `onInputs`). */
    fun connected() {
        isConnected = true
        connection++
        for (entry in book.all.toList()) if (entry.failures > 0) book.note(entry.with { endPause() })
    }

    fun disconnected() {
        isConnected = false
    }

    /** Looked for on this socket, after its last send and refusal. */
    fun isLookedUp(entry: OutboxEntry, lane: OutboxLane) = lane.isLookedUp && entry.sentOn != connection

    /** What is still awaited on this very socket may be on its way behind what was looked up. */
    fun lookedUp(lane: OutboxLane) {
        for (entry in lane.entries.toList()) if (entry.status != InFlight && entry.sentOn != NOWHERE) book.note(entry.with { sentOn = NOWHERE })
    }

    fun pump(lane: OutboxLane) {
        ends.prove(lane) { isLookedUp(it, lane) }
        grow(lane, ports.now)
        if (!isConnected) return
        if (lane.entries.none { it.status == InFlight }) sendNext(lane)
        // Whoever was refused can be taken back after a look-up only.
        look(lane, lane.entries.filter { it.status == Rejected && it.isUncertain && !isLookedUp(it, lane) })
    }

    private fun grow(lane: OutboxLane, now: Moment) {
        for (entry in lane.entries.toList()) {
            if (!entry.isUrgent) continue
            if (entry.isTooOld(now)) book.happened(entry.with { status = NotSent })
            else if (isUnheardOf(entry, lane) && entry.age(now) > UNHEARD) book.happened(entry.with { status = AnsweredElsewhere })
            // As before the Retry: it was looked up then, and nothing was sent since.
            else if (entry.isRetryWaiting && entry.retriedAge(now) > WINDOW) book.happened(entry.with { status = NotDelivered; retriedAt = 0 })
            else if (isOver(entry, lane, now) && settlesIn(entry, lane, now) <= 0) book.happened(entry.with { status = NotDelivered; retriedAt = 0 })
        }
    }

    /** Looked for, not there, and it does not go out again. */
    private fun isOver(entry: OutboxEntry, lane: OutboxLane, now: Moment) =
        entry.status == Unknown && entry.isProvenAbsent && isConnected && isLookedUp(entry, lane) && !mayGoAgain(entry, lane, now)

    /**
     * Half a minute after the last send, and after this connection looked for the first time: the bytes of a socket that
     * died can be as late as the outage was long.
     */
    private fun settlesIn(entry: OutboxEntry, lane: OutboxLane, now: Moment) = maxOf(entry.lastElapsed, lane.lookedAt) + SETTLING - now.elapsed

    /**
     * The next command of the thread, if it may go. Messages, and what makes a thread, go as in T3 (apps/mobile
     * `createThreadOutboxDelivery` at 7a93e6fa, MIT, see NOTICE): the first of them again and again, the same under the same
     * id, until the server answers, and those behind it wait. The server has a receipt of each id and does it once, so
     * nothing has to be looked up before. Only an urgent one, which would come too late, is looked up and given up.
     */
    private fun sendNext(lane: OutboxLane) {
        val now = ports.now
        val open = lane.entries.filter { it.isUnresolved }
        if (lane.mustLook && !lane.cannotLook && open.any { it.isUrgent }) return look(lane)
        var isHeld = false
        for ((at, entry) in open.withIndex()) when {
            isHeld && !entry.isUrgent -> Unit
            entry.status == Queued -> {
                if (isUnheardOf(entry, lane)) return
                val payload = if (entry.everSent) entry.command.payload else ports.ready(entry.command)
                if (payload != null) return send(if (payload == entry.command.payload) entry else entry.with { command = command.copy(payload = payload) }, open.take(at))
                isHeld = true
            }
            !entry.isUrgent -> if (entry.pauseLeft(now) == 0L) return send(entry, open.take(at)) else isHeld = true
            !isLookedUp(entry, lane) -> if (!lane.cannotLook) return look(lane, listOf(entry))
            mayGoAgain(entry, lane, now) -> return send(entry, open.take(at))
            !holdsNothingUp(entry, lane, now) -> return
        }
    }

    /** Nothing more is done about an urgent one by itself, so what is behind it may pass. */
    private fun holdsNothingUp(entry: OutboxEntry, lane: OutboxLane, now: Moment): Boolean = entry.overtaken || lane.isGone || entry.clockAge(now) > WINDOW

    /** What may still be on its way on this very socket must be looked for on the next one: nothing is gained by asking on this. */
    private fun look(lane: OutboxLane, unseen: List<OutboxEntry>) {
        if (unseen.any { !lane.isLookedUp || it.isReplyOver }) look(lane)
    }

    private fun look(lane: OutboxLane) {
        guarded("ask for a thread") { ports.transport.wantsThread(lane.threadId) }
    }

    /** In a thread that is not there nothing urgent can be done. */
    private fun mayGoAgain(entry: OutboxEntry, lane: OutboxLane, now: Moment) = entry.mayGoAgain(now) && !lane.isGone

    /** The inbox can know of a request before its thread does. The answer waits for it a while, and so does what is behind it. */
    private fun isUnheardOf(entry: OutboxEntry, lane: OutboxLane) =
        entry.status == Queued && entry.effect is Effect.Request && lane.facts != null && !ends.isPending(entry, lane)

    /** [passed]: those before it. The urgent ones among them are never sent by themselves from now on. In one step: neither may be stored without the other. */
    private fun send(entry: OutboxEntry, passed: List<OutboxEntry>) {
        val now = ports.now
        val sent = entry.with {
            total++
            status = InFlight
            if (sends++ == 0) {
                firstSentAt = now.wall
                firstElapsed = now.elapsed
            }
            lastSentAt = now.wall
            lastElapsed = now.elapsed
            sentOn = connection
            isProvenAbsent = false
            isReplyOver = false
        }
        if (!book.storeBefore(sent, passed.filter { it.isUrgent && it.status != Queued && !it.overtaken }.map { it.with { overtaken = true } })) return
        if (!guarded("send a command") { ports.transport.send(sent.command) }) book[sent.id]?.let { if (it.status == InFlight) book.note(it.with { status = Unknown; if (!isUrgent) pause(now) }) }
    }

    // The clock

    fun overdue(now: Moment) {
        for (entry in book.all.toList()) {
            if (!isAwaited(entry) || entry.sentAge(now) <= OVERDUE) continue
            book.note(entry.with { isReplyOver = true })
            guarded("close a socket") { ports.transport.replyOverdue(entry.id) }
        }
    }

    /** Also what may have been sent on this socket although the transport threw: only another socket can be looked up on. */
    private fun isAwaited(entry: OutboxEntry) =
        isConnected && !entry.isReplyOver && (entry.status == InFlight || (entry.status == Unknown && entry.isUrgent && entry.sentOn == connection))

    /** When something changes if nothing else happens before. */
    fun wakeAt(now: Moment): Long? {
        var first = book.retryIn() ?: NOTHING
        for (entry in book.all) first = minOf(first, wakeIn(entry, book.lane(entry.command.threadId), now))
        return if (first == NOTHING) null else now.wall + first
    }

    private fun wakeIn(entry: OutboxEntry, lane: OutboxLane, now: Moment): Long = when {
        isUnheardOf(entry, lane) -> UNHEARD + 1 - entry.age(now)
        !entry.isUrgent && entry.status == Unknown -> entry.pauseLeft(now).takeIf { isConnected && it > 0 } ?: NOTHING
        entry.status == Queued -> if (entry.isUrgent) WINDOW + 1 - entry.age(now) else NOTHING
        entry.isRetryWaiting -> WINDOW + 1 - entry.retriedAge(now)
        isAwaited(entry) -> OVERDUE + 1 - entry.sentAge(now)
        isOver(entry, lane, now) -> settlesIn(entry, lane, now)
        // From then on it holds nothing up.
        entry.status == Unknown && isConnected && !entry.overtaken && entry.clockAge(now) <= WINDOW -> WINDOW + 1 - entry.clockAge(now)
        entry.status == Acked -> entry.sentAge(now).let { (if (it <= WINDOW) WINDOW else OutboxEntry.DAY) + 1 - it }
        else -> NOTHING
    }

    private companion object {
        const val OVERDUE = 30_000L
        const val UNHEARD = 10_000L
        const val NOTHING = Long.MAX_VALUE
    }
}
