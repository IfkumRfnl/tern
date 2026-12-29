package dev.terncode.testing

import dev.terncode.testing.OutboxFault as Fault
import dev.terncode.testing.outbox.AnswerRequest
import dev.terncode.testing.outbox.Intent
import dev.terncode.testing.outbox.OutboxPorts
import dev.terncode.testing.outbox.OutboxUnderTest
import dev.terncode.testing.outbox.Reply
import dev.terncode.testing.outbox.ShownCommand
import dev.terncode.testing.outbox.Status
import dev.terncode.testing.outbox.StopRun
import dev.terncode.testing.outbox.StoreFailed
import dev.terncode.testing.outbox.StoredCommand
import dev.terncode.testing.outbox.Submission
import dev.terncode.testing.outbox.ThreadFacts

/**
 * Not the outbox: a list in memory that shows that the suites can be passed, and that each [Fault] fails them. It has no
 * transport, database or coroutines, and nothing in the app may use it.
 */
internal class ToyOutbox(private val ports: OutboxPorts, private val fault: Fault? = null) : OutboxUnderTest {
    private val rows = ArrayList<ToyRow>()
    private val facts = HashMap<String, ThreadFacts>()
    private val blind = HashSet<String>()
    private val missing = HashSet<String>()
    private var open = false
    private val now get() = ports.clock.nowMillis()

    init {
        for (stored in ports.store.readAll()) {
            val state = RowState.read(stored.state)
            when {
                state != null -> rows += ToyRow(stored.command, if (state.status == Status.InFlight) state.copy(status = Status.Unknown) else state)
                fault == Fault.DropsDamaged -> Unit
                fault == Fault.DamagedThrows -> error("a damaged row")
                else -> damaged(stored)
            }
        }
        if (fault == Fault.AgeFromStart) rows.forEach { it.state = it.state.copy(since = now) }
    }

    private fun damaged(stored: StoredCommand) {
        val status = if (fault == Fault.DamagedIsQueued) Status.Queued else Status.Unreadable
        rows += ToyRow(stored.command, RowState(status, now, Kind.of(stored.command), stored.command.payload.substringBefore(' ')))
        if (fault == Fault.DamagedIsRewritten) ports.store.write(stored.copy(state = rows.last().state.text()))
    }

    private fun stored(row: ToyRow, state: RowState) = StoredCommand(row.command, (if (fault == Fault.ForgetsCount) state.copy(sends = 0) else state).text())

    private fun tell(row: ToyRow) {
        val all = if (fault == Fault.TellsEverything) rows.toList() else listOf(row)
        for (one in all) try {
            ports.listener.changed(one.command.threadId, one.command.commandId)
        } catch (failed: RuntimeException) {
            if (fault == Fault.ListenerEscapes) throw failed
        }
    }

    private fun install(row: ToyRow, next: RowState) {
        if (row.state == next) return
        val isShown = row.state.status != next.status
        if (isShown && fault == Fault.TellsBefore) tell(row)
        row.state = next
        if (isShown && fault != Fault.TellsBefore) tell(row)
    }

    /** What must be on disk before it counts. */
    private fun put(row: ToyRow, next: RowState): Boolean {
        try {
            ports.store.write(stored(row, next))
        } catch (_: StoreFailed) {
            if (fault == Fault.SendsAfterFailedWrite) return true
            if (fault == Fault.CountsFailedWrite) row.state = row.state.copy(sends = row.state.sends + 1)
            return false
        }
        install(row, next)
        return true
    }

    /** What is so, whether it can be stored or not. */
    private fun force(row: ToyRow, next: RowState) {
        if (row.state == next) return
        try {
            ports.store.write(stored(row, next))
        } catch (_: StoreFailed) {
            // The next start finds the older state and looks the command up again.
        }
        install(row, next)
    }

    override fun submit(intent: Intent): String = enter(intent)

    override fun stop(stop: StopRun): String = enter(stop)

    private fun enter(wanted: Submission): String {
        val uncertain = rows.filter { it.command.threadId == wanted.threadId && it.state.status == Status.Unknown }
        if (fault == Fault.EditKeepsId) uncertain.firstOrNull()?.let { return it.command.commandId }
        val row = ToyRow(ports.ids.command(wanted), RowState(Status.Queued, now, Kind.of(wanted), (wanted as? AnswerRequest)?.requestId.orEmpty()))
        val overtaken = if (fault == Fault.KeepsGoingWhenOvertaken) emptyList() else uncertain.map { it to it.state.copy(overtaken = true) }
        if (fault == Fault.OvertakesBeforeStored) overtaken.forEach { (one, state) -> ports.store.write(stored(one, state)); one.state = state }
        if (fault == Fault.KeepsWhatWasNotStored) rows += row
        if (fault != Fault.SendBeforeStore) ports.store.writeAll(overtaken.map { (one, state) -> stored(one, state) } + stored(row, row.state))
        overtaken.forEach { (one, state) -> one.state = state }
        if (fault != Fault.KeepsWhatWasNotStored) rows += row
        tell(row)
        pump()
        if (fault == Fault.SendBeforeStore) ports.store.write(stored(row, row.state))
        return row.command.commandId
    }

    private fun find(commandId: String) = rows.firstOrNull { it.command.commandId == commandId }

    override fun retry(commandId: String) {
        val row = find(commandId) ?: return
        val state = row.state
        val all = fault == Fault.RetriesEverything
        val next = when {
            state.status == Status.NotDelivered || all -> state.copy(status = Status.Unknown, sends = 0, firstAt = if (fault == Fault.RetryHasNoClock) Long.MAX_VALUE else now, overtaken = false)
            state.status == Status.NotSent && (state.kind == Kind.Message) -> state.copy(status = Status.Queued, since = now)
            else -> return
        }
        ports.store.write(stored(row, next))
        install(row, next)
        facts[row.command.threadId]?.let { resolve(row.command.threadId, it) }
        pump()
        if (fault == Fault.TapIsNewMessage && state.status == Status.NotSent) ports.transport.send(row.command.copy(commandId = ports.ids.next("cmd")))
    }

    override fun discard(commandId: String): Boolean {
        val row = find(commandId) ?: return false
        val mayGo = when (row.state.status) {
            Status.Unknown -> row.command.threadId in blind && fault != Fault.NoWayOutUnreadable || fault == Fault.DiscardsUncertain
            Status.InFlight, Status.Acked, Status.Confirmed -> false
            Status.Unreadable -> fault != Fault.DamagedStays
            else -> true
        }
        if (!mayGo) return false
        if (fault == Fault.DiscardsInMemory) rows.remove(row)
        ports.store.delete(commandId)
        rows.remove(row)
        tell(row)
        pump()
        return true
    }

    override fun connected() {
        open = true
        if (fault == Fault.ConnectionIsLookUp) rows.forEach { it.absent = true }
        pump()
    }

    override fun disconnected() {
        open = false
        facts.clear()
        blind.clear()
        missing.clear()
        for (row in rows) {
            row.absentNow = false
            row.lastAt = 0
            if (row.state.status != Status.InFlight) continue
            val next = row.state.copy(status = Status.Unknown)
            when (fault) {
                Fault.StopsAtFailedDisconnect -> { ports.store.write(stored(row, next)); install(row, next) }
                Fault.SilentOnDisconnect -> row.state = next
                else -> force(row, next)
            }
        }
    }

    override fun synchronized(threadId: String, facts: ThreadFacts) {
        blind.remove(threadId)
        this.facts[threadId] = facts
        for (row in rows) if (row.command.threadId == threadId && !row.isIn(facts) && row.state.status != Status.InFlight) row.found(absent = true)
        resolve(threadId, facts)
        pump()
    }

    override fun observed(threadId: String, facts: ThreadFacts) {
        this.facts[threadId] = facts
        resolve(threadId, facts)
        pump()
    }

    override fun gone(threadId: String) {
        if (fault == Fault.IgnoresMissing) return
        blind.remove(threadId)
        missing += threadId
        facts[threadId] = ThreadFacts(emptySet(), emptySet())
        for (row in rows.filter { it.command.threadId == threadId }) {
            row.found(absent = true)
            val isOver = row.state.status == Status.Unknown || row.state.status == Status.NotDelivered
            if (isOver) force(row, row.state.copy(status = if (fault == Fault.MissingConfirms) Status.Confirmed else Status.NotDelivered))
        }
        pump()
    }

    override fun cannotLookUp(threadId: String) {
        blind += threadId
        facts.remove(threadId)
    }

    private fun resolve(threadId: String, facts: ThreadFacts) {
        if (threadId in missing) return
        for (row in rows.filter { it.command.threadId == threadId && it.isIn(facts) }) {
            val status = if (row.state.kind == Kind.Message) seenMessage(row.state.status) else seenRequest(row.state.status)
            if (status != null) force(row, row.state.copy(status = status))
        }
    }

    private fun seenMessage(status: Status): Status? = when (status) {
        Status.InFlight, Status.Acked, Status.Unknown, Status.NotDelivered -> Status.Confirmed
        Status.Unreadable -> Status.Confirmed.takeIf { fault == Fault.DamagedIsConfirmed }
        else -> null
    }

    private fun seenRequest(status: Status): Status? = when (status) {
        Status.Acked -> Status.Confirmed
        Status.Queued, Status.Unknown, Status.NotDelivered ->
            if (fault == Fault.ElsewhereIsConfirmed) Status.Confirmed else Status.AnsweredElsewhere.takeIf { fault != Fault.AnswersTwice || status != Status.Queued }
        Status.InFlight -> Status.AnsweredElsewhere.takeIf { fault == Fault.ElsewhereWhileWaiting }
        else -> null
    }

    override fun reply(commandId: String, reply: Reply) {
        val row = find(commandId)
        if (row == null) { if (fault == Fault.LateReplyThrows) error("who is $commandId?") else return }
        if (row.state.status == Status.NotDelivered && fault == Fault.LateReplyIgnored) return
        if (row.state.status !in AWAITED) return
        val accepted = if (fault == Fault.AckIsConfirmed || row.state.kind == Kind.Stop) Status.Confirmed else Status.Acked
        force(row, row.state.copy(status = if (reply is Reply.Refused) Status.Rejected else accepted))
        facts[row.command.threadId]?.let { resolve(row.command.threadId, it) }
        pump()
    }

    override fun tick() {
        for (row in rows.filter { open }) {
            val isWaiting = row.state.status == Status.InFlight || row.state.status == Status.Unknown && !row.absentNow && row.command.threadId !in blind
            val from = if (fault == Fault.OverdueFromFirst) row.state.firstAt else row.lastAt
            if (!isWaiting || row.lastAt == 0L || now - from < 30_000 || row.isReported) continue
            row.isReported = true
            ports.transport.replyOverdue(row.command.commandId)
        }
        if (fault == Fault.TellsEveryTick) rows.forEach(::tell)
        pump()
    }

    // What goes out

    private fun pump() {
        age()
        for ((thread, list) in rows.groupBy { it.command.threadId }) {
            pumpThread(thread, list)
        }
    }

    /** 008.12 */
    private fun age() {
        for (row in rows.filter { it.state.status == Status.Queued }) {
            val isMessage = row.state.kind == Kind.Message
            if (fault == (if (isMessage) Fault.SendsOldMessages else Fault.SendsOldAnswers)) continue
            if (now - row.state.since > if (isMessage) DAY else WINDOW) force(row, row.state.copy(status = Status.NotSent))
        }
    }

    private fun pumpThread(thread: String, list: List<ToyRow>) {
        if (list.any { it.state.status == Status.InFlight } && fault != Fault.TwoInFlight) return
        // What is uncertain goes first, and only once the thread has shown that all of it is missing.
        for (row in list.filter { it.state.status == Status.Unknown && isOver(it) && (it.absent || fault == Fault.GivesUpBlind) }) {
            force(row, row.state.copy(status = if (fault == Fault.SentIsNotSent) Status.NotSent else Status.NotDelivered))
        }
        val uncertain = list.filter { it.state.status == Status.Unknown }
        if (uncertain.isNotEmpty() && uncertain.all { (it.absentNow || fault == Fault.NoResync) && !isOver(it) }) return send(uncertain.first())
        val blocks = setOfNotNull(Status.InFlight, Status.Unknown, Status.Unreadable.takeIf { fault == Fault.DamagedBlocks }, Status.NotSent.takeIf { fault == Fault.OldMessagesBlock })
        if (list.any { it.state.status in blocks } && fault != Fault.TwoInFlight) return
        if (thread !in facts && list.any { it.state.status != Status.Queued || it.state.kind == Kind.Request } && thread !in blind) return
        list.filter { it.state.status == Status.Queued }.minByOrNull { it.state.since }?.let(::send)
    }

    private fun isOver(row: ToyRow): Boolean {
        val state = row.state
        val isLate = now - state.firstAt > WINDOW && fault != Fault.NoWindow
        return state.overtaken || isLate || state.sends >= 3 && fault != Fault.NoLimit
    }

    private fun send(row: ToyRow) {
        if (!open) return
        val isFirst = row.state.firstAt == 0L
        val next = row.state.copy(status = Status.InFlight, sends = row.state.sends + 1, firstAt = if (isFirst) now else row.state.firstAt)
        if (fault == Fault.SendBeforeStore) install(row, next) else if (!put(row, next)) return
        row.sent(now)
        val command = if (fault == Fault.NewCommandId && next.sends > 1) row.command.copy(commandId = ports.ids.next("cmd")) else row.command
        try {
            ports.transport.send(command)
        } catch (failed: RuntimeException) {
            if (fault == Fault.SubmitThrows) throw failed
            force(row, row.state.copy(status = if (fault == Fault.ThrowIsRefusal) Status.Rejected else Status.Unknown))
        }
    }

    override fun status(commandId: String): Status? = find(commandId)?.state?.status

    override fun commands(): List<String> = rows.map { it.command.commandId }

    private val live = HashMap<String, ArrayList<ShownCommand>>()

    override fun list(threadId: String): List<ShownCommand> {
        val lines = rows.filter { it.command.threadId == threadId || fault == Fault.ListOfAll }.map { ShownCommand(it.command.commandId, it.state.status, it.command.payload) }
        return if (fault == Fault.LiveList) live.getOrPut(threadId) { ArrayList() }.also { it.clear(); it += lines } else lines
    }

    private companion object {
        const val WINDOW = 120_000L
        const val DAY = 86_400_000L
        val AWAITED = setOf(Status.InFlight, Status.Unknown, Status.NotDelivered, Status.AnsweredElsewhere)
    }
}
