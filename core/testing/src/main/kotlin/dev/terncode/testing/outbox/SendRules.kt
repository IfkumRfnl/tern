package dev.terncode.testing.outbox

import dev.terncode.testing.outbox.OutboxWorld.Companion.DAY
import dev.terncode.testing.outbox.OutboxWorld.Companion.MAX_SENDS
import dev.terncode.testing.outbox.OutboxWorld.Companion.WINDOW

/** What the world knows about one command. */
internal class Track(val threadId: String, var since: Long) {
    var sends = 0
    var retries = 0
    var retriedAt = 0L
    var firstSentAt = 0L
    var lastSentAt = 0L
    var lastConnection = -1
    var sinceRetry = 0
    var mayBeLost = false
    var wasLost = false
    var absentOnConnection = -1
    var overtaken = false
    var answered = false
    var accepted = false

    /** A look-up after the last send (and after the submission) did not find it. */
    var isKnownAbsent = false

    /** On which connection that was found: it proves nothing on the next (T-0104e 2). */
    var provenOn = -1
    var isDiscarded = false

    /** The user is taking it back right now: it may be gone from the store already. */
    var isLeaving = false

    /** Discarded where no look-up was possible: nothing has to wait for it. */
    var isFree = false
    var lastWriteFailed = false
    var mayHaveForgotten = false

    /** Its transport threw, or it was refused: a look-up on the same socket is as good as one on the next. */
    var threw = false

    /** Decision 011. By the server's clock, at the first send. */
    var firstSentAtServer = 0L

    /** Looked up after the last send and the last refusal, and not in what was shown; that proves something only if it reaches far enough. */
    var isUnseen = false

    /** Before the last refusal. */
    var wasKnownAbsent = false

    /** The server said no, and that was no in the end (011.2). */
    var wasRejected = false

    /** The user chose "Send the same message again". */
    var isTapped = false

    /** The user sent something else in the thread while it was unknown. */
    var isPassable = false

    /** When the user tapped a message that had waited too long: from then on it has a new place in the order. */
    var tappedAt = -1L
    val wantedAt = since
}

fun OutboxWorld.sends(commandId: String): List<OutboxWorld.Sent> = sent.filter { it.command.commandId == commandId }

/** The rules of every send: PLAN.md 4.3 and, when the world is strict, decision 008. */
internal class SendRules(private val world: OutboxWorld) {
    val tracks = LinkedHashMap<String, Track>()

    private val third = ThirdRules(world)

    /** In the order the user wanted them; a message that waited for the user's tap counts from the tap. */
    private val order = LinkedHashSet<String>()

    private fun fail(what: String): Nothing = world.fail(what)

    private fun track(commandId: String, threadId: String) = tracks.getOrPut(commandId) { Track(threadId, world.now) }

    // What happens to commands

    fun accept(commandId: String, threadId: String) {
        track(commandId, threadId)
        order += commandId
    }

    /** The user sends something else: what is uncertain in this thread is overtaken. Returns those that were not before. */
    fun overtake(submission: Wanted): List<Track> {
        val ofThread = tracks.filterValues { it.threadId == submission.threadId }
        for ((id, track) in ofThread) if (world.outbox.status(id) == Status.Unknown) track.isPassable = true
        return ofThread.values.filter { it.mayBeLost && !it.overtaken && (!world.isOpen || it.lastConnection != world.connection) }.onEach { it.overtaken = true }
    }

    fun refused(stored: Set<String>, overtaken: List<Track>) {
        if (stored.isNotEmpty()) fail("submit threw although it had stored $stored")
        overtaken.forEach { it.overtaken = false }
    }

    fun retried(commandId: String, status: Status?) {
        val track = tracks[commandId] ?: return
        if (status == Status.NotSent) {
            track.since = world.now
            track.tappedAt = world.now
            order.remove(commandId)
            order += commandId
        } else if (status == Status.NotDelivered) again(track)
    }

    /** Retry does nothing for one that may have arrived, and "Send the same message again" is for that one only: neither excuses a send for the other. */
    private fun again(track: Track) {
        // It is stored first, and when that fails nothing has changed.
        if (world.disk.fails(world.disk.calls)) return
        track.retries++
        track.sinceRetry = 0
        track.retriedAt = world.now
    }

    fun tapped(commandId: String, status: Status?) {
        val track = tracks[commandId] ?: return
        if (status != Status.Unknown) return
        track.isTapped = true
        again(track)
    }

    /** Where no look-up is possible the user may go on (008.4, 011.3), and what waited behind may go out before discard returns. */
    private fun isFree(track: Track) = track.threadId in world.server.unreadable || world.third && world.threads.cannotBeLookedUp(track.threadId)

    private var statusBefore: Status? = null

    fun discarding(commandId: String, status: Status?) {
        val track = tracks[commandId] ?: return
        statusBefore = status
        track.isLeaving = true
        track.wasLost = track.mayBeLost
        if (isFree(track)) track.mayBeLost = false
    }

    fun discarded(commandId: String, done: Boolean) {
        val track = tracks[commandId] ?: return
        val isFree = isFree(track)
        track.isLeaving = false
        if (done) track.isDiscarded = true else track.mayBeLost = track.wasLost
        track.isFree = done && isFree
        if (done && world.third && !isFree) third.checkDiscard(commandId, track, statusBefore)
    }

    fun sending(command: OutgoingCommand) {
        val track = track(command.commandId, command.threadId)
        if (track.sends++ == 0) {
            track.firstSentAt = world.now
            track.firstSentAtServer = world.serverNow
        }
        track.lastSentAt = world.now
        track.lastConnection = world.connection
        track.sinceRetry++
        track.answered = false
        track.mayBeLost = true
        track.isKnownAbsent = false
        track.isUnseen = false
        track.absentOnConnection = -1
        track.threw = false
    }

    fun threw(commandId: String) { tracks[commandId]?.threw = true }

    fun answered(commandId: String, reply: Reply) {
        val track = tracks[commandId] ?: return
        if (world.third && reply is Reply.Refused) return third.refused(commandId, track, reply)
        track.answered = true
        track.mayBeLost = false
        if (reply is Reply.Accepted) track.accepted = true
    }

    /** What could not be written, the next start does not know. */
    fun restarted() = tracks.values.filter { it.lastWriteFailed }.forEach {
        it.answered = false
        it.mayHaveForgotten = true
        it.isKnownAbsent = it.isKnownAbsent || it.wasKnownAbsent
    }

    fun writing(commandId: String) { tracks[commandId]?.lastWriteFailed = true }

    fun wrote(commandId: String) { tracks[commandId]?.lastWriteFailed = false }

    /** The thread shows what is there: whatever is missing is known to be missing, whatever is there is settled. */
    fun lookedUp(threadId: String, facts: ThreadFacts) {
        observed(threadId, facts)
        for ((id, track) in tracks) {
            if (track.threadId != threadId || isThere(id, facts)) continue
            // What is awaited on this very socket may still be on its way.
            val isAwaited = track.lastConnection == world.connection && !track.threw && threadId !in world.server.gone
            if (isAwaited) continue
            track.mayBeLost = false
            track.isUnseen = true
            if (!world.third || third.proves(id, track, facts)) known(track) else track.provenOn = -1
        }
    }

    /** More of what the same subscription shows. */
    fun paged(threadId: String, facts: ThreadFacts) {
        observed(threadId, facts)
        for ((id, track) in tracks) {
            if (track.threadId == threadId && track.isUnseen && !isThere(id, facts) && third.proves(id, track, facts)) known(track)
        }
    }

    private fun known(track: Track) {
        track.isKnownAbsent = true
        track.provenOn = world.connection
    }

    fun observed(threadId: String, facts: ThreadFacts) {
        for ((id, track) in tracks) {
            if (track.threadId != threadId) continue
            val there = isThere(id, facts)
            track.absentOnConnection = if (there) -1 else world.connection
            if (there || track.lastConnection != world.connection) track.mayBeLost = false
        }
    }

    /** A request of a thread that does not exist was not answered. */
    private fun isThere(commandId: String, facts: ThreadFacts) = tracks.getValue(commandId).threadId !in world.server.gone && effectIn(commandId, facts)

    fun effectIn(commandId: String, facts: ThreadFacts): Boolean {
        val submission = world.submitted[commandId]
        if (submission is AnswerRequest) return submission.requestId !in facts.pendingRequestIds
        if (submission is CreateThread) return !world.server.isMissing(submission.threadId)
        return world.sent.lastOrNull { it.command.commandId == commandId }?.command?.messageId in facts.messageIds
    }

    // What the outbox may do

    fun check(command: OutgoingCommand) {
        val id = command.commandId
        if (!world.isOpen) fail("sent without a socket")
        if (world.disk[id]?.command != command) fail("sent before it was stored")
        for (other in world.sent.map { it.command }) {
            if (other.commandId == id && other != command) fail("the same command id with another content: $other, $command")
            if (other.commandId != id && other.messageId != null && other.messageId == command.messageId) fail("a message id under two command ids")
        }
        for ((other, track) in tracks) {
            if (other != id && track.threadId == command.threadId && track.mayBeLost && !hasForgotten(other, track)) fail("$other of the same thread has no answer yet")
        }
        order.takeWhile { it != id }.filter { tracks.getValue(it).threadId == command.threadId && tracks.getValue(it).wantedAt != tracks[id]?.tappedAt }
            .firstOrNull { world.outbox.status(it) in UNRESOLVED && !third.mayBePassed(tracks.getValue(it)) }?.let { fail("sent before $it, which was submitted earlier") }
        tracks[id]?.let { if (it.sends > 0) checkAgain(command, it) }
        if (world.strict) checkStrict(command, tracks[id])
    }

    /** The late no to what was not delivered could not be written, and the next start knows nothing of it. */
    private fun hasForgotten(commandId: String, track: Track) = track.mayHaveForgotten && world.outbox.status(commandId) == Status.NotDelivered

    private fun checkAgain(command: OutgoingCommand, track: Track) {
        if (track.answered) fail("sent again after the server answered")
        if (track.absentOnConnection != world.connection && !third.needsNoLookUp(track)) fail("sent again before the thread was synchronized without its effect")
        if (track.retries == 0 && track.sinceRetry >= MAX_SENDS) fail("sent more than $MAX_SENDS times")
        if (track.retries == 0 && world.now - track.firstSentAt > WINDOW) fail("sent again ${world.now - track.firstSentAt} ms after the first time")
        if (track.retries == 0 && track.overtaken) fail("sent again after the user sent something else in the thread")
        if (track.sinceRetry >= MAX_SENDS) fail("${track.sinceRetry} sends after one Retry of ${command.commandId}")
    }

    private fun checkStrict(command: OutgoingCommand, track: Track?) {
        if (command.commandId in world.disk.injected) fail("an unreadable command was sent")
        val wanted = world.submitted[command.commandId] ?: world.entering
        if (track == null || track.sends == 0) checkNeed(command, wanted)
        if (track == null) return
        if (track.isDiscarded) fail("sent after the user took it back")
        if (track.lastWriteFailed) fail("sent although the write before it failed")
        val isLookedFor = if (world.third) track.isUnseen || third.needsNoLookUp(track) else track.isKnownAbsent
        if (track.sends > 0 && !isLookedFor) fail("sent again without a look-up after the last send")
        if (track.sends > 0 && track.retries > 0 && world.now - track.retriedAt > WINDOW) fail("sent again ${world.now - track.retriedAt} ms after the Retry")
        if (track.sends == 0 && world.crashes == 0) checkAge(wanted, track)
    }

    /** 008.12 */
    private fun checkAge(wanted: Wanted?, track: Track) {
        val limit = if (wanted is SendMessage || wanted is CreateThread) DAY else WINDOW
        if (world.third && limit == WINDOW && world.now < track.since) fail("sent for the first time ${track.since - world.now} ms before the user wanted it (011.13)")
        if (world.now - track.since > limit) fail("sent for the first time ${world.now - track.since} ms after the user wanted it")
    }

    /** 008.1: what replaces a command waits for its look-up. 008.5: an answer needs a request that waits. */
    private fun checkNeed(command: OutgoingCommand, wanted: Wanted?) {
        val shown = world.shown[command.threadId]
        when (wanted) {
            is SendMessage -> {
                val first = wanted.replaces ?: return
                val track = tracks.getValue(first)
                if (track.sends == 0 || track.isFree) return
                if (!track.isKnownAbsent && !track.answered) fail("sent before it is known whether $first arrived")
                if (shown != null && effectIn(first, shown)) fail("sent although $first, which it replaces, arrived")
            }
            is AnswerRequest -> if (command.threadId !in world.server.gone && shown != null && wanted.requestId !in shown.pendingRequestIds) fail("answered ${wanted.requestId}, which does not wait")
            else -> Unit
        }
    }

    /** 008.3, the number is not in the decision: anything below ten seconds is before every plausible limit. */
    fun checkOverdue(commandId: String) {
        val track = tracks[commandId] ?: fail("an unknown reply is overdue")
        if (track.sends == 0 || track.answered) fail("the reply of $commandId is not awaited")
        if (!world.isOpen) fail("a reply is overdue on a socket that is gone")
        if (world.now - track.lastSentAt < 10_000) fail("overdue ${world.now - track.lastSentAt} ms after the last send")
    }

    /** What cannot be read any more cannot hold its thread up. */
    fun unreadable(commandIds: Set<String>) = commandIds.mapNotNull { tracks[it] }.forEach { it.mayBeLost = false }

    private companion object {
        val UNRESOLVED = setOf(Status.Queued, Status.InFlight, Status.Unknown)
    }
}
