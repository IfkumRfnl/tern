package dev.terncode.sync.outbox

import dev.terncode.sync.outbox.OutboxEntry.Companion.MAX_SENDS
import dev.terncode.sync.outbox.OutboxEntry.Companion.WINDOW
import dev.terncode.sync.outbox.OutboxStatus.Acked
import dev.terncode.sync.outbox.OutboxStatus.InFlight
import dev.terncode.sync.outbox.OutboxStatus.NotDelivered
import dev.terncode.sync.outbox.OutboxStatus.NotSent
import dev.terncode.sync.outbox.OutboxStatus.Queued
import dev.terncode.sync.outbox.OutboxStatus.Unknown

/**
 * The user's commands on their way to one environment (PLAN.md 4.3 "Uncertain mutations", docs/decisions/006, 008 and 011).
 * A state machine: it is told what happens and reacts, on the sync thread, before the call returns. A command is in the
 * store before it is sent and stays there until its effect was seen or the user took it back. [submit], [retry],
 * [sendAgain] and [discard] throw what the store throws, and then nothing has changed; nothing else throws. What could go
 * wrong and what stops it: core/sync/THREATS.md.
 */
class Outbox(private val ports: OutboxPorts) {
    private val book = OutboxBook(ports)
    private val ends = OutboxEnds(book)
    private val pump = OutboxPump(ports, book, ends, ::guarded)
    private var depth = 0

    init {
        for (entry in book.all.toList()) ends.forgetIfOld(entry, ports.now)
        book.takeChanged()
    }

    /** One thing that happens, then what could not be stored before. Whoever listens is told when all of it has happened. */
    private inline fun <T> act(what: () -> T): T {
        val wasBehind = depth++ == 0 && book.isBehind
        try {
            val result = what()
            if (wasBehind) book.catchUp()
            return result
        } finally {
            if (--depth == 0) tell()
        }
    }

    private fun tell() {
        for ((threadId, commandId) in book.takeChanged()) guarded("tell of a command") { ports.listener.changed(threadId, commandId) }
    }

    private fun guarded(what: String, step: () -> Unit): Boolean = try {
        step()
        true
    } catch (e: Exception) {
        ports.problem(what, e)
        false
    }

    private fun lane(entry: OutboxEntry) = book.lane(entry.command.threadId)

    // What the user does

    /** The user pressed Send. When this returns, the command is in the store. Throws [CommandTooLong]. */
    fun submit(new: NewCommand): String = act {
        val now = ports.now
        val id = ports.nextId("command")
        val messageId = if (new.effect == Effect.Message) ports.nextId("message") else null
        val payload = new.payload(id, messageId)
        if (payload.length > OutboxLimits.COMMAND) throw CommandTooLong(payload.length, OutboxLimits.COMMAND)
        val lane = book.lane(new.threadId)
        val entry = OutboxEntry(OutboxCommand(id, new.threadId, messageId, payload), new.effect, new.isUrgent, Queued)
        entry.since = now.wall
        entry.sinceElapsed = now.elapsed
        entry.place = book.nextPlace()
        entry.seenPending = ends.isPending(entry, lane)
        // In one step with the new one: neither may be there without the other.
        book.add(entry, lane.entries.filter { it.status == Unknown && !it.overtaken }.map { it.with { overtaken = true; isTapped = false } })
        pump.pump(lane)
        id
    }

    /**
     * The user pressed Retry on a command that was not delivered, or Send on one that had waited too long: the same command,
     * under its old id. Nothing happens to any other, and an urgent one that is late stays unsent.
     */
    fun retry(commandId: String) = act {
        val entry = book[commandId] ?: return@act
        val now = ports.now
        if (entry.status == NotDelivered) book.store(
            entry.with {
                status = Unknown
                retriedAt = maxOf(now.wall, 1)
                retriedElapsed = now.elapsed
                sends = 0
                firstSentAt = 0
                firstElapsed = OutboxEntry.NEVER
                overtaken = false
            },
        ) else if (entry.status == NotSent && !entry.isUrgent) book.store(
            entry.with {
                status = Queued
                since = now.wall
                sinceElapsed = now.elapsed
                place = book.nextPlace()
            },
        ) else return@act
        pump.pump(lane(entry))
    }

    /**
     * The user chose "Send the same message again" on one that may have arrived, also if something else was sent since: the
     * identical command goes out once more, after a look-up, within two minutes or not at all. Nothing for any other.
     */
    fun sendAgain(commandId: String) = act {
        val entry = book[commandId]?.takeIf { it.status == Unknown && !it.isRetryWaiting } ?: return@act
        val now = ports.now
        book.store(
            entry.with {
                isTapped = true
                retriedAt = maxOf(now.wall, 1)
                retriedElapsed = now.elapsed
                sends = MAX_SENDS - 1
                overtaken = false
            },
        )
        pump.pump(lane(entry))
    }

    /**
     * The user takes back a command, to edit or to drop it. False: it is on its way, or may have arrived and can still be
     * looked up. Where [OutboxItem.mayHaveArrived], the user must be told before.
     */
    fun discard(commandId: String): Boolean = act {
        val entry = book[commandId] ?: return@act false
        val lane = lane(entry)
        if (!lane.canDiscard(entry)) return@act false
        book.remove(entry)
        pump.pump(lane)
        true
    }

    // What it is told

    /** A socket is open. No thread is synchronized on it yet. */
    fun connected() = act {
        if (pump.isConnected) disconnected()
        pump.connected()
        for (lane in book.lanes()) pump.pump(lane)
    }

    /** The socket is gone. Replies to what was sent on it come late or never. */
    fun disconnected() = act {
        pump.disconnected()
        for (lane in book.lanes()) {
            book.changeLane(lane) {
                forgetThread()
                forgetConnection()
            }
            ends.forgetProofs(lane)
            // Nothing to store: a row in flight is uncertain at the next start.
            for (entry in lane.entries.toList()) if (entry.status == InFlight) book.note(entry.with { status = Unknown })
            book.dropIfEmpty(lane)
        }
    }

    /** The stream of [threadId] reached `synchronized` on the present socket: a look-up. [facts] may be read until the next call. */
    fun synchronized(threadId: String, facts: ThreadFacts) = act {
        val lane = book.lane(threadId)
        book.changeLane(lane) {
            this.facts = facts
            isGone = false
            lookedUp(ports.elapsedMillis())
        }
        pump.lookedUp(lane)
        ends.confirm(lane, facts, complete = true)
        pump.pump(lane)
    }

    /** A synchronized thread changed, or more of its history is known. */
    fun observed(threadId: String, facts: ThreadFacts) = act {
        val lane = book.laneOrNull(threadId) ?: return@act
        if (lane.facts == null) return@act
        lane.facts = facts
        ends.confirm(lane, facts, complete = false)
        pump.pump(lane)
    }

    /** The server has no such thread, or it was deleted: a look-up that found nothing. */
    fun gone(threadId: String) = act {
        val lane = book.lane(threadId)
        book.changeLane(lane) {
            facts = null
            isGone = true
            lookedUp(ports.elapsedMillis())
        }
        pump.lookedUp(lane)
        ends.gone(lane)
        pump.pump(lane)
    }

    /** The server answers, and does not let this client follow [threadId]. */
    fun cannotLookUp(threadId: String) = act {
        val lane = book.lane(threadId)
        book.changeLane(lane) {
            forgetThread()
            isBarred = true
        }
        pump.pump(lane)
    }

    /**
     * This look-up of [threadId] failed, and the next may not: busy, a broken stream, a snapshot that cannot be read. After
     * half a minute of nothing else the user may go on without knowing. [since]: when it began by the clock of the process,
     * if that was not now.
     */
    fun lookUpFailed(threadId: String, since: Long = ports.elapsedMillis()) = act {
        val lane = book.lane(threadId)
        book.changeLane(lane) {
            forgetThread()
            streamFailed(since, ports.elapsedMillis())
        }
        pump.pump(lane)
    }

    /** A page of the history of [threadId] could not be had, or could again ([isWell]). Its stream goes on. */
    fun historyCame(threadId: String, isWell: Boolean) = act {
        val lane = book.laneOrNull(threadId) ?: return@act
        book.changeLane(lane) { if (isWell) pageCame() else pageFailed(ports.elapsedMillis()) }
        pump.pump(lane)
    }

    /**
     * Older pages of [threadId] would tell nothing more on this connection: there are none, or enough were read. What was
     * refused can be let go then, with a warning; what is uncertain stays so.
     */
    internal fun nothingMore(threadId: String) = act {
        val lane = book.laneOrNull(threadId) ?: return@act
        book.changeLane(lane) { isExhausted = true }
    }

    internal fun isExhausted(threadId: String): Boolean = book.laneOrNull(threadId)?.isExhausted != false

    /** The stream of [threadId] is not caught up any more, or nobody follows it. */
    fun unsynchronized(threadId: String) = act {
        val lane = book.laneOrNull(threadId) ?: return@act
        book.changeLane(lane) { forgetThread() }
        book.dropIfEmpty(lane)
    }

    /** The answer to a command. It may be late: for one that was sent again, given up or taken back. */
    fun reply(commandId: String, reply: OutboxReply): Unit = act {
        val entry = book[commandId]
        if (entry == null) ends.repliedLate(commandId, reply)
        else if (entry.everSent) {
            ends.replied(entry, lane(entry), reply, pump.connection)
            pump.pump(lane(entry))
        }
    }

    /** After every change of the clock: when [wakeAt] says, or late. */
    fun tick() = act {
        val now = ports.now
        pump.overdue(now)
        for (lane in book.lanes()) {
            for (entry in lane.entries.toList()) ends.forgetIfOld(entry, now)
            pump.pump(lane)
        }
        book.triedAll()
        book.catchUp()
    }

    /** When [tick] has something to do, if nothing else happens before. */
    fun wakeAt(): Long? = pump.wakeAt(ports.now)

    // What there is

    /** Null for a command the outbox does not know (any more). */
    fun status(commandId: String): OutboxStatus? = book[commandId]?.status

    /** It was done and seen. Remembered for the last few. */
    fun isConfirmed(commandId: String): Boolean = ends.isConfirmed(commandId)

    /** Why the server refused it. */
    fun refusal(commandId: String): String? = book[commandId]?.item(false)?.refusal

    /** Every command that is not done, in the order they were submitted. */
    fun commands(): List<String> = book.ids

    /** Those of one thread, as a list that never changes. */
    fun list(threadId: String): List<OutboxItem> = book.laneOrNull(threadId)?.items() ?: emptyList()

    fun command(commandId: String): OutboxCommand? = book[commandId]?.command

    /** Whether what [threadId] shows can change anything here. */
    fun isWaiting(threadId: String): Boolean = book.laneOrNull(threadId)?.entries?.any { it.isUnresolved || it.status in OutboxEnds.MAY_BE_THERE } == true

    /** Whether the stream of [threadId] must stay open although nobody looks at it: something sent has no known end yet. */
    fun needsThread(threadId: String): Boolean {
        val lane = book.laneOrNull(threadId) ?: return false
        val now = ports.now
        return lane.entries.any {
            when (it.status) {
                Queued -> lane.mustLook && !lane.cannotLook
                // Also where it cannot be looked up: now and then it is tried (docs/decisions/011.3).
                Unknown -> true
                InFlight -> !lane.cannotLook
                Acked -> !lane.cannotLook && it.sentAge(now) <= WINDOW
                else -> it.isUncertain && !lane.cannotLook && pump.isConnected
            }
        }
    }

    /** Threads for which a message waits that was never sent. */
    internal fun unsent(): Set<String> = book.all.filter { it.status == Queued && it.effect == Effect.Message }.mapTo(LinkedHashSet()) { it.command.threadId }

    /** Whether older pages of [threadId] would tell something: it was looked for in what is shown, and that proves nothing. */
    fun wantsHistory(threadId: String): Boolean {
        val lane = book.laneOrNull(threadId) ?: return false
        return lane.facts != null && lane.entries.any { it.effect == Effect.Message && it.isUncertain && !it.isProvenAbsent && pump.isLookedUp(it, lane) }
    }
}
