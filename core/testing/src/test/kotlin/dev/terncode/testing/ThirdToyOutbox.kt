package dev.terncode.testing

import dev.terncode.testing.ThirdFault as Fault
import dev.terncode.testing.outbox.AnswerRequest
import dev.terncode.testing.outbox.CommandTooLong
import dev.terncode.testing.outbox.CreateThread
import dev.terncode.testing.outbox.Intent
import dev.terncode.testing.outbox.OutboxPorts
import dev.terncode.testing.outbox.OutboxUnderTest
import dev.terncode.testing.outbox.Refusal
import dev.terncode.testing.outbox.Reply
import dev.terncode.testing.outbox.ShownCommand
import dev.terncode.testing.outbox.Status
import dev.terncode.testing.outbox.StopRun
import dev.terncode.testing.outbox.ThreadFacts
import dev.terncode.testing.outbox.Wanted

/** Not the outbox, as [ToyOutbox]: it keeps decisions 008 and 011, and each [Fault] breaks one rule of 011. */
internal class ThirdToyOutbox(ports: OutboxPorts, fault: Fault? = null) : ThirdToyBase(ports, fault), OutboxUnderTest {
    private val facts = HashMap<String, ThreadFacts>()
    private val missing = HashSet<String>()
    private val troubles = LookUpTroubles(fault) { now }
    private var open = false

    // The user

    override fun submit(intent: Intent): String = enter(intent)

    override fun stop(stop: StopRun): String = enter(stop)

    override fun create(create: CreateThread): String = enter(create)

    private fun enter(wanted: Wanted): String {
        val uncertain = rows.filter { it.thread == wanted.threadId && it.state.status == Status.Unknown }
        if (fault == Fault.OvertakesBeforeLimit) uncertain.forEach { it.state = it.state.copy(overtaken = true) }
        val row = ThirdRow(ports.ids.third(wanted), ThirdState(Status.Queued, now, thirdKind(wanted), (wanted as? AnswerRequest)?.requestId.orEmpty()))
        val length = row.command.payload.length
        if (length > (if (fault == Fault.LimitOfT3) 120_000 else 200_000) && fault != Fault.NoLimit) throw CommandTooLong(length)
        val overtaken = uncertain.map { it to it.state.copy(overtaken = true) }
        ports.store.writeAll(overtaken.map { (one, state) -> stored(one, state) } + stored(row, row.state))
        overtaken.forEach { (one, state) -> one.state = state }
        rows += row
        tell(row)
        pump()
        return row.command.commandId
    }

    private fun find(commandId: String) = rows.firstOrNull { it.command.commandId == commandId }

    private fun again(row: ThirdRow) {
        val next = row.state.again(now)
        ports.store.write(stored(row, next))
        install(row, if (fault == Fault.TapForEver) next.copy(sent = next.sent.copy(window = Long.MAX_VALUE / 2)) else next)
    }

    override fun retry(commandId: String) {
        val row = find(commandId) ?: return
        val state = row.state
        when {
            state.status == Status.NotDelivered || state.status == Status.Unknown && fault == Fault.RetryIsSendAgain -> again(row)
            state.status == Status.NotSent && state.kind == ThirdKind.Message -> {
                val next = state.copy(status = Status.Queued, since = now)
                ports.store.write(stored(row, next))
                install(row, next)
            }
            else -> return
        }
        facts[row.thread]?.let { resolve(row.thread, it) }
        pump()
    }

    override fun sendAgain(commandId: String) {
        val row = find(commandId) ?: return
        val isMine = row.state.status == Status.Unknown || fault == Fault.SendAgainIsRetry && row.state.status == Status.NotDelivered
        if (!isMine || fault == Fault.NotWhenOvertaken && row.state.overtaken) return
        if (fault == Fault.SendsAgainUnderNewId) {
            if (open) ports.transport.send(row.command.copy(commandId = ports.ids.next("cmd")))
            return
        }
        if (fault == Fault.TapIsForgotten) row.state = row.state.again(now) else again(row)
        pump()
    }

    override fun discard(commandId: String): Boolean {
        val row = find(commandId) ?: return false
        if (!mayGo(row)) return false
        ports.store.delete(commandId)
        rows.remove(row)
        tell(row)
        pump()
        return true
    }

    private fun mayGo(row: ThirdRow): Boolean = when (row.state.status) {
        Status.InFlight, Status.Acked, Status.Confirmed -> false
        Status.Unknown -> troubles.mayGoOn(row.thread) || fault == Fault.DiscardsUnproven && row.unseen
        Status.Rejected -> row.proven || troubles.mayGoOn(row.thread) || fault == Fault.DiscardsRejected
        else -> true
    }

    // The connection and the threads

    override fun connected() {
        open = true
        pump()
    }

    override fun disconnected() {
        open = false
        facts.clear()
        missing.clear()
        troubles.disconnected()
        for (row in rows) {
            row.unseen = false
            row.lastHere = 0
            if (row.state.status == Status.InFlight) force(row, row.state.copy(status = Status.Unknown))
        }
    }

    override fun synchronized(threadId: String, facts: ThreadFacts) {
        troubles.worked(threadId)
        missing -= threadId
        this.facts[threadId] = facts
        look(threadId, facts, isNew = true)
        resolve(threadId, facts)
        pump()
    }

    override fun observed(threadId: String, facts: ThreadFacts) {
        this.facts[threadId] = facts
        if (fault != Fault.IgnoresPages) look(threadId, facts, isNew = fault == Fault.LiveIsLookUp)
        resolve(threadId, facts)
        pump()
    }

    /** What is missing is known to be missing as far as [facts] reach. */
    private fun look(threadId: String, facts: ThreadFacts, isNew: Boolean) {
        for (row in rows.filter { it.thread == threadId && it.state.status != Status.InFlight && !it.isIn(facts) }) {
            if (isNew) row.unseen = true
            if (row.unseen && proves(row, facts)) row.proven = true
        }
    }

    private fun proves(row: ThirdRow, facts: ThreadFacts): Boolean {
        if (row.state.kind != ThirdKind.Message || facts.isComplete || fault == Fault.BoundedIsProof) return true
        if (fault == Fault.NeverProves) return false
        val sent = if (fault == Fault.PastTheLastSend) row.state.last + (server() - now) else row.state.first
        return facts.oldestAt?.let { it < sent } == true
    }

    private fun server() = if (fault == Fault.PhoneClock) now else ports.clock.serverMillis() ?: now

    override fun gone(threadId: String) {
        missing += threadId
        facts[threadId] = ThreadFacts(emptySet(), emptySet())
        for (row in rows.filter { it.thread == threadId && it.state.status != Status.InFlight }) {
            row.unseen = true
            row.proven = true
            if (row.state.kind == ThirdKind.Create) {
                if (fault == Fault.MissingProvesCreate && row.state.status == Status.Unknown) force(row, row.state.copy(status = Status.Confirmed))
            } else if (row.state.status == Status.Unknown) {
                force(row, row.state.copy(status = if (fault == Fault.GoneAtOnce) Status.NotDelivered else Status.Unknown, overtaken = true))
            }
        }
        pump()
    }

    override fun cannotLookUp(threadId: String) {
        troubles.barred(threadId)
        troubles.failed(threadId)
        facts.remove(threadId)
    }

    override fun lookUpFailed(threadId: String) {
        troubles.failed(threadId)
        facts.remove(threadId)
        if (fault == Fault.FailureIsAbsence) rows.filter { it.thread == threadId }.forEach { it.unseen = true; it.proven = true }
    }

    private fun resolve(threadId: String, facts: ThreadFacts) {
        if (threadId in missing) return
        for (row in rows.filter { it.thread == threadId || fault == Fault.AnyThreadProvesCreate && it.state.kind == ThirdKind.Create }) {
            val isMade = row.state.kind == ThirdKind.Message && fault == Fault.CreateProvesMessages && rows.any { it.thread == threadId && it.state.kind == ThirdKind.Create }
            val next = if (row.isIn(facts) || isMade) seen(row.state) else null
            if (next != null) force(row, row.state.copy(status = next))
        }
    }

    private fun seen(state: ThirdState): Status? = when (state.kind) {
        ThirdKind.Message -> Status.Confirmed.takeIf { state.status in AWAITED || state.status == Status.Rejected && fault != Fault.RejectedForEver }
        ThirdKind.Create -> Status.Confirmed.takeIf { state.status in AWAITED && (fault != Fault.CreateNeedsReply || state.status == Status.Acked) }
        ThirdKind.Request -> when (state.status) {
            Status.Acked -> Status.Confirmed
            Status.Queued, Status.Unknown, Status.NotDelivered -> Status.AnsweredElsewhere
            else -> null
        }
        ThirdKind.Stop -> null
    }

    override fun reply(commandId: String, reply: Reply) {
        val row = find(commandId) ?: return
        when (reply) {
            is Reply.Accepted -> accepted(row)
            is Reply.Refused -> refused(row, reply)
        }
        facts[row.thread]?.let { resolve(row.thread, it) }
        pump()
    }

    private fun accepted(row: ThirdRow) {
        val status = row.state.status
        val isOpen = status in AWAITED || status == Status.AnsweredElsewhere || status == Status.Rejected && fault != Fault.RejectedAgainstAnswer
        if (isOpen && status != Status.Acked) force(row, row.state.copy(status = if (row.state.kind == ThirdKind.Stop) Status.Confirmed else Status.Acked))
    }

    private fun refused(row: ThirdRow, reply: Reply.Refused) {
        val status = row.state.status
        if (status == Status.Acked && fault == Fault.RefusalDropsAck) return force(row, row.state.copy(status = Status.Rejected))
        if (status != Status.InFlight && status != Status.Unknown && status != Status.NotDelivered) return
        if (fault != Fault.LookUpOutlivesRefusal) row.forgetLookUp()
        val isFirst = row.state.sends == 1 && !row.state.retried || fault == Fault.EarlyRefusalOfRepeat
        val isFinal = fault == Fault.EveryRefusalIsFinal || when (reply.kind) {
            Refusal.PreviouslyRejected -> fault != Fault.PreviousIsAmbiguous
            Refusal.BeforeAnything -> isFirst && fault != Fault.NoRefusalIsFinal
            Refusal.Ambiguous -> false
        }
        val text = if (fault == Fault.WholeRefusal) reply.message else reply.message.take(2_000)
        force(row, row.state.copy(status = if (isFinal) Status.Rejected else Status.Unknown, refusal = text.takeIf { fault != Fault.RefusalNotKept }))
        if (!isFinal && fault != Fault.NoLookUpAfterRefusal && open) ports.transport.wantsLookUp(row.thread)
    }

    override fun tick() {
        for (row in rows.filter { open }) {
            val isWaiting = row.state.status == Status.InFlight || row.state.status == Status.Unknown && !row.unseen && !troubles.isBarred(row.thread) && fault != Fault.NoLookUpAfterRefusal
            if (!isWaiting || row.lastHere == 0L || now - row.lastHere < 30_000 || row.isReported) continue
            row.isReported = true
            ports.transport.replyOverdue(row.command.commandId)
        }
        pump(isEvent = false)
    }

    // What goes out

    private fun pump(isEvent: Boolean = true) {
        if (isEvent) wait.event()
        age()
        for ((thread, list) in rows.groupBy { it.thread }) pumpThread(thread, list)
    }

    private fun age() {
        for (row in rows.filter { it.state.status == Status.Queued }) {
            val age = now - row.state.since
            val isPatient = row.state.kind == ThirdKind.Message || row.state.kind == ThirdKind.Create
            val isTooOld = age > (if (isPatient) DAY else WINDOW) || age < 0 && isNegativeTooOld(fault, isStart, row.state.kind, -age)
            if (isTooOld) force(row, row.state.copy(status = Status.NotSent))
        }
    }

    private fun pumpThread(thread: String, list: List<ThirdRow>) {
        if (list.any { it.state.status == Status.InFlight }) return
        for (row in list.filter { it.state.status == Status.Unknown && isOver(it) && it.proven && hasSettled(it) }) force(row, row.state.copy(status = Status.NotDelivered))
        val uncertain = list.filter { it.state.status == Status.Unknown }
        val next = uncertain.firstOrNull { it.unseen && (!isOver(it) || fault == Fault.SendsAgainByItself && !it.proven && it.state.sends < 3 && !it.state.overtaken) }
        if (uncertain.all { it.unseen } && next != null) return send(next)
        val passes = fault != Fault.UnprovenBlocks || uncertain.all { it.proven }
        if (uncertain.any { !it.unseen || !isOver(it) } || !passes) return
        if (thread !in facts && list.any { it.state.status != Status.Queued || it.state.kind == ThirdKind.Request } && !troubles.isBarred(thread)) return
        val isBorn = thread !in missing || list.none { it.state.kind == ThirdKind.Create }
        val queued = list.filter { it.state.status == Status.Queued }
        val first = if (fault == Fault.MessageBeforeThread) queued.maxByOrNull { it.state.since * 2 + if (it.state.kind == ThirdKind.Create) 0 else 1 } else queued.minByOrNull { it.state.since }
        if (first != null && (isBorn || first.state.kind == ThirdKind.Create)) send(first)
    }

    private fun isOver(row: ThirdRow) = row.state.overtaken || now - row.state.window > WINDOW || row.state.sends >= 3

    /** 011.6 */
    private fun hasSettled(row: ThirdRow): Boolean = when (fault) {
        Fault.AtOnce -> true
        Fault.FromTheFirstSend -> now - row.state.window >= 30_000
        Fault.WaitsForAnotherLookUp -> false
        else -> now - row.state.last >= 30_000
    }

    private fun send(row: ThirdRow) {
        if (!open) return
        val state = row.state
        val sent = ThirdSends(state.sends + 1, if (state.window == 0L) now else state.window, if (state.first == 0L) server() else state.first, now, state.retried)
        val next = state.copy(status = Status.InFlight, sent = sent)
        if (!put(row, next)) return
        row.forgetLookUp()
        row.lastHere = now
        row.isReported = false
        try {
            ports.transport.send(row.command)
        } catch (_: RuntimeException) {
            force(row, row.state.copy(status = Status.Unknown))
        }
    }

    override fun status(commandId: String): Status? = find(commandId)?.state?.status

    override fun commands(): List<String> = rows.map { it.command.commandId }

    override fun list(threadId: String): List<ShownCommand> = rows.filter { it.thread == threadId }.map { ShownCommand(it.command.commandId, it.state.status, it.command.payload) }

    /** Something in this thread was looked for, and what was shown does not reach far enough to say that it is not there. */
    fun mustLookBack(threadId: String) =
        rows.any { it.thread == threadId && it.state.kind == ThirdKind.Message && it.unseen && !it.proven && (it.state.status == Status.Unknown || it.state.status == Status.Rejected) }

    override fun refusal(commandId: String): String? = find(commandId)?.state?.refusal

    private companion object {
        const val WINDOW = 120_000L
        const val DAY = 86_400_000L
        val AWAITED = setOf(Status.InFlight, Status.Acked, Status.Unknown, Status.NotDelivered)
    }
}
