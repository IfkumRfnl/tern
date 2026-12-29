package dev.terncode.testing

import dev.terncode.testing.outbox.CreateThread
import dev.terncode.testing.outbox.Intent
import dev.terncode.testing.outbox.OutboxClock
import dev.terncode.testing.outbox.OutboxPorts
import dev.terncode.testing.outbox.OutboxTransport
import dev.terncode.testing.outbox.OutgoingCommand
import dev.terncode.testing.outbox.Reply
import dev.terncode.testing.outbox.Status
import dev.terncode.testing.outbox.StopRun
import dev.terncode.testing.outbox.ThreadFacts
import dev.terncode.testing.session.EnvironmentPorts
import dev.terncode.testing.session.EnvironmentUnderTest
import dev.terncode.testing.session.Handle
import dev.terncode.testing.session.LoneSessionUnderTest
import dev.terncode.testing.session.SessionUnderTest
import dev.terncode.testing.session.ThreadWatcher

/** One mistake each. Up to LooksForUnreadable decision 008, then 008.10 again and decision 011. */
@Suppress("unused")
internal enum class EnvironmentFault {
    SavesCursorOfFailed, SavesHeld, SavesCursorFirst, SkipsFailed, SavesLate, WatcherIsStreamError, WatcherStopsCommit,
    LateValue, LateHistory, LateTurnItem, LateCache, LateFailure, CloseByThread, LeavesStream, CacheOverwrites,
    OutboxIsStreamError, OutboxErrorEscapes, ClockStopsAtError, NoClock, NeverLooks, LeavesLookUp, ClosesUsersThread, IgnoresMissing, LooksForUnreadable,
    HalfApplied, SavesPastFailed, ResumesAfterFailed, FailedIsSkipped,
    NoPages, OnePage, PagesWithoutEnd, PagesOnceEver, PagesAlways, PageIsNoLookUp, FirstWindowIsAll,
    AsksFast, StopsAsking, AsksAfterwards, FailuresUntold, BarredIsFailure,
    RetriesWithEvents, EventsPushRetry, NoRetry,
    SaysWhatFailed, SameWaits, AsksOnce, ForgetsShown, BusyIsNewer, ErrorStays, WaitOutlivesSocket;

    val rule: String get() = when {
        this <= LooksForUnreadable -> "008"
        this <= FailedIsSkipped -> "008.10"
        this <= FirstWindowIsAll -> "011.1"
        this <= BarredIsFailure -> "011.3"
        this <= NoRetry -> "011.8"
        else -> "011.15"
    }
}

/** Not the sync: sessions that keep the values they saw, around the toy outbox. It shows that the suites can be passed, and each [EnvironmentFault] fails them. */
internal class ToyEnvironment(val ports: EnvironmentPorts, val fault: EnvironmentFault? = null) : EnvironmentUnderTest {
    var isConnected = false
        private set
    private val sessions = ArrayList<ToySession>()
    private var timer: Handle? = null
    private val outboxPorts = OutboxPorts(
        object : OutboxTransport {
            override fun send(command: OutgoingCommand) = ports.server.send(command)

            override fun replyOverdue(commandId: String) = ports.server.replyOverdue(commandId)

            override fun wantsLookUp(threadId: String) { sessions.filter { it.threadId == threadId }.forEach { it.lookAgain() } }
        },
        ports.store,
        object : OutboxClock {
            override fun nowMillis() = ports.clock.nowMillis()

            override fun serverMillis() = ports.clock.serverMillis()
        },
        ports.ids, ports.listener,
    )
    private val outbox = when (fault) {
        EnvironmentFault.OutboxErrorEscapes, EnvironmentFault.ClockStopsAtError -> ToyOutbox(outboxPorts, OutboxFault.StopsAtFailedDisconnect)
        EnvironmentFault.OutboxIsStreamError -> ToyOutbox(outboxPorts, OutboxFault.ListenerEscapes)
        EnvironmentFault.RetriesWithEvents -> ThirdToyOutbox(outboxPorts, ThirdFault.StoreAtEveryEvent)
        EnvironmentFault.EventsPushRetry -> ThirdToyOutbox(outboxPorts, ThirdFault.StorePushedByEvents)
        EnvironmentFault.NoRetry -> ThirdToyOutbox(outboxPorts, ThirdFault.StoreNeverAgain)
        else -> ThirdToyOutbox(outboxPorts)
    }
    val rules = outbox as? ThirdToyOutbox

    /** After everything that happens: the clock runs while something is undecided, and threads are open while one is looked for. */
    fun keep() {
        val undecided = outbox.commands().filter { outbox.status(it) in UNDECIDED }
        if (undecided.isNotEmpty() && timer == null && fault != EnvironmentFault.NoClock) timer = ports.clock.after(1_000) { timer = null; run { outbox.tick() } }
        val sought = outbox.commands().filter { outbox.status(it) in SOUGHT || fault == EnvironmentFault.LooksForUnreadable }.map(::threadOf).toSet()
        val leaves = fault != EnvironmentFault.LeavesLookUp && fault != EnvironmentFault.AsksAfterwards
        for (session in sessions.toList()) if (session.isOwn && session.threadId !in sought && leaves) close(session)
        if (fault == EnvironmentFault.ClosesUsersThread) sessions.firstOrNull { !it.isOwn && sought.isEmpty() && outbox.commands().isNotEmpty() }?.let(::close)
        if (!isConnected || fault == EnvironmentFault.NeverLooks) return
        for (threadId in sought) if (sessions.none { it.threadId == threadId }) start(ToySession(this, threadId, isOwn = true) { })
    }

    private fun threadOf(commandId: String) = ports.store.keys().firstOrNull { it.commandId == commandId }?.threadId ?: ""

    fun run(what: () -> Unit) {
        try {
            what()
        } catch (failed: RuntimeException) {
            if (fault == EnvironmentFault.OutboxErrorEscapes || fault == EnvironmentFault.OutboxIsStreamError) throw failed
            if (fault == EnvironmentFault.ClockStopsAtError) return
        }
        keep()
    }

    /** What a thread shows is told to the outbox. */
    fun tell(threadId: String, facts: ThreadFacts, isLookUp: Boolean) {
        if (fault == EnvironmentFault.OutboxIsStreamError) if (isLookUp) outbox.synchronized(threadId, facts) else outbox.observed(threadId, facts)
        run { if (isLookUp) outbox.synchronized(threadId, facts) else outbox.observed(threadId, facts) }
    }

    fun gone(threadId: String) = run { outbox.gone(threadId) }

    fun failed(threadId: String, isBarred: Boolean) {
        if (rules == null || fault == EnvironmentFault.FailuresUntold) return
        run { if (isBarred) outbox.cannotLookUp(threadId) else outbox.lookUpFailed(threadId) }
    }

    override fun connected() {
        isConnected = true
        sessions.toList().forEach { it.connected() }
        run { outbox.connected() }
    }

    override fun disconnected() {
        isConnected = false
        sessions.forEach { it.disconnected() }
        run { outbox.disconnected() }
    }

    override fun open(threadId: String, watcher: ThreadWatcher): SessionUnderTest {
        sessions.filter { it.threadId == threadId }.forEach { old -> if (fault != EnvironmentFault.LeavesStream) close(old) else old.isClosed = true }
        return start(ToySession(this, threadId, isOwn = false, watcher))
    }

    private fun start(session: ToySession): ToySession {
        sessions += session
        session.load()
        return session
    }

    private fun close(session: ToySession) {
        sessions.remove(session)
        session.end()
    }

    fun closedByUser(session: ToySession) {
        if (fault == EnvironmentFault.CloseByThread) sessions.filter { it.threadId == session.threadId }.forEach(::close) else close(session)
        keep()
    }

    override fun submit(intent: Intent): String = outbox.submit(intent).also { keep() }

    override fun create(create: CreateThread): String = outbox.create(create).also { keep() }

    override fun retry(commandId: String) = try { outbox.retry(commandId) } finally { keep() }

    override fun sendAgain(commandId: String) = try { outbox.sendAgain(commandId) } finally { keep() }

    override fun discard(commandId: String): Boolean = outbox.discard(commandId).also { keep() }

    override fun reply(commandId: String, reply: Reply) = run { outbox.reply(commandId, reply) }

    override fun status(commandId: String): Status? = outbox.status(commandId)

    private companion object {
        val UNDECIDED = setOf(Status.Queued, Status.InFlight, Status.Unknown)
        val SOUGHT = setOf(Status.InFlight, Status.Unknown, Status.Acked)
    }
}

/** One session of a toy environment that has nothing else in it. */
internal class ToyLone(private val environment: ToyEnvironment, threadId: String, watcher: ThreadWatcher) : LoneSessionUnderTest {
    private val session = environment.open(threadId, watcher)

    override fun connected() = environment.connected()

    override fun disconnected() = environment.disconnected()

    override fun close() = session.close()

    override fun cursor() = session.cursor()

    override fun view() = session.view()

    override fun error() = session.error()

    override fun loadEarlier() = session.loadEarlier()

    override fun reconcilePendingWork() = session.reconcilePendingWork()
}
