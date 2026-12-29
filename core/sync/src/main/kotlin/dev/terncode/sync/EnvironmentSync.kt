package dev.terncode.sync

import dev.terncode.sync.outbox.NewCommand
import dev.terncode.sync.outbox.Outbox
import dev.terncode.sync.outbox.OutboxCommand
import dev.terncode.sync.outbox.OutboxItem
import dev.terncode.sync.outbox.OutboxPorts
import dev.terncode.sync.outbox.OutboxReply
import dev.terncode.sync.outbox.OutboxStatus
import dev.terncode.sync.outbox.OutboxTransport
import dev.terncode.sync.shell.ShellIdentity
import dev.terncode.sync.shell.ShellListener
import dev.terncode.sync.shell.ShellSession
import dev.terncode.sync.thread.LookUp
import dev.terncode.sync.thread.PageBudget
import dev.terncode.sync.thread.ThreadChange
import dev.terncode.sync.thread.ThreadListener
import dev.terncode.sync.thread.ThreadSearch
import dev.terncode.sync.thread.ThreadSession
import dev.terncode.sync.thread.ThreadState

/** What the server's configuration says about its streams. */
class ServerTraits(val shell: ShellIdentity?, val pagedThreadSnapshots: Boolean)

/** A thread that is shown. Another one of the same thread ends it. */
class OpenThread internal constructor(val threadId: String, val session: ThreadSession, internal val listener: ThreadListener, private val end: (OpenThread) -> Unit) {
    /** It is not shown any more. The second time, or after another one was opened, nothing. */
    fun close() = end(this)
}

/**
 * Everything of one environment that has state: the shell, the open threads and the outbox, which nobody else reaches:
 * after everything that is done to it the clock is set and the threads it wants are opened and left. Every call must be
 * made on its sync thread. States handed to listeners are immutable and may go anywhere.
 */
class EnvironmentSync(private val ports: SyncPorts, outbox: OutboxPorts, shellListener: ShellListener) {
    val shell = ShellSession(ports, shellListener)
    private val outbox =
        Outbox(OutboxPorts(Wanting(outbox.transport), outbox.store, outbox.nowMillis, outbox.nextId, outbox.listener, outbox.problem, outbox.serverMillis, outbox.elapsedMillis, outbox.ready))

    private inner class Following(val threadId: String) : ThreadSearch.Asker {
        val session = ThreadSession(threadId, ports, ::changed)
        val search = ThreadSearch(threadId, session, ports, this, budgets.getOrPut(threadId) { PageBudget() })

        /** Null: only the outbox wants it. */
        var shown: OpenThread? = null
        var reported = LookUp.Open
        var isAskedAgain = false

        private val isFollowed get() = threads[threadId] === this
        override val isShown get() = shown != null
        override val isWanted get() = isFollowed && outbox.needsThread(threadId)
        override val wantsHistory get() = isFollowed && outbox.wantsHistory(threadId)

        private fun changed(state: ThreadState, change: ThreadChange) {
            shown?.let { ports.guarded("show a thread") { it.listener.changed(state, change) } }
            report(this, isOnce = false)
        }

        override fun lookedUp() = report(this, isOnce = true)

        override fun failed() {
            if (isFollowed && outbox.isWaiting(threadId)) use { outbox.lookUpFailed(threadId) }
        }

        override fun heardNothing(since: Long) {
            if (isFollowed && outbox.isWaiting(threadId)) use { outbox.lookUpFailed(threadId, since) }
        }

        override fun nothingMore() {
            if (isFollowed && !outbox.isExhausted(threadId)) use { outbox.nothingMore(threadId) }
        }

        override fun historyCame(isWell: Boolean) {
            if (!isFollowed) return
            use {
                outbox.historyCame(threadId, isWell)
                outbox.observed(threadId, search.reach)
            }
        }

        fun connected(traits: ServerTraits) {
            search.connected()
            session.connected(traits.pagedThreadSnapshots)
        }

        fun disconnected() {
            search.disconnected()
            session.disconnected()
        }
    }

    private val threads = HashMap<String, Following>()
    private val left = LeftThreads()
    private val budgets = HashMap<String, PageBudget>()

    /** Of threads with a message that was waiting at the start. */
    private val rollbacks = HashMap<String, String>()

    /** Told by [flush]. */
    internal var flushed: () -> Unit = {}
    private val wanted = LinkedHashSet<String>()
    private var traits: ServerTraits? = null

    /** The rows were asked for with this, before the configuration was there. */
    private var openedAs: ShellIdentity? = null
    private var isClosed = false
    private var depth = 0
    private var timer: Cancellable? = null
    private var timerAt = 0L
    private var sweep: Cancellable? = null

    fun start() {
        if (isClosed) return
        shell.open()
        for (id in outbox.unsent()) ports.store.loadThread(id) { kept -> kept?.let { rollbacks[id] = it.data.thread.rollbackRequestId.orEmpty() } }
        setClock()
    }

    // Threads

    /** Shows [threadId]: the listener is told at once what there is. */
    fun openThread(threadId: String, listener: ThreadListener): OpenThread {
        check(!isClosed) { "the environment is closed" }
        threads[threadId]?.let { if (it.shown != null) leave(it) }
        val following = follow(threadId)
        val open = OpenThread(threadId, following.session, listener, ::closeThread)
        following.shown = open
        ports.guarded("show a thread") { listener.changed(following.session.state, ThreadChange.EVERYTHING) }
        return open
    }

    private fun follow(threadId: String): Following = threads[threadId] ?: Following(threadId).also { new ->
        threads[threadId] = new
        new.session.interest = new
        new.session.open(left.take(threadId))
        traits?.let(new::connected)
    }

    private fun closeThread(open: OpenThread) {
        val following = threads[open.threadId]?.takeIf { it.shown === open } ?: return
        following.shown = null
        if (!outbox.needsThread(open.threadId)) leave(following)
    }

    private fun leave(following: Following) {
        val id = following.threadId
        if (threads[id] === following) threads.remove(id)
        following.shown = null
        following.search.disconnected()
        outbox.unsynchronized(id)
        following.session.close()?.let { left.put(id, it) }
    }

    /** The stream of a thread moved: the outbox is told what that says about its commands. [isOnce]: it was looked at, perhaps once more. */
    private fun report(following: Following, isOnce: Boolean) {
        val id = following.threadId
        if (threads[id] !== following) return
        val now = following.session.lookUp
        val isNew = now != following.reported
        following.reported = now
        when (now) {
            LookUp.Synchronized -> if (isNew) use { outbox.synchronized(id, following.search.reach) } else if (outbox.isWaiting(id)) use { outbox.observed(id, following.search.reach) }
            LookUp.Gone -> if (isNew || (isOnce && outbox.isWaiting(id))) use { outbox.gone(id) }
            LookUp.Impossible -> if (isNew) use { outbox.cannotLookUp(id) }
            LookUp.Open -> if (isNew) use { outbox.unsynchronized(id) }
        }
    }

    // The connection

    /** A socket is open, and the machine said before what it is: its rows are asked for at once. */
    fun opened(identity: ShellIdentity) {
        if (isClosed) return
        openedAs = identity
        shell.connected(identity)
    }

    fun connected(traits: ServerTraits) {
        if (isClosed) return
        if (this.traits != null) disconnected()
        this.traits = traits
        if (openedAs == null || openedAs != traits.shell) shell.connected(traits.shell)
        openedAs = null
        for (following in threads.values.toList()) following.connected(traits)
        use { outbox.connected() }
    }

    fun disconnected() {
        if (isClosed) return
        traits = null
        openedAs = null
        wanted.clear()
        use { outbox.disconnected() }
        shell.disconnected()
        for (following in threads.values.toList()) following.disconnected()
    }

    /** The app came back to the foreground on a socket that stayed open. */
    fun resubscribe() {
        if (isClosed) return
        shell.resubscribe()
        for (following in threads.values.toList()) following.session.resubscribe()
    }

    /** The app goes to the background: what waits to be written is written. */
    fun flush() {
        shell.flush()
        for (following in threads.values.toList()) following.session.flush()
        flushed()
    }

    /** The machine is let go. What waits to be written is written; nothing is told, sent or asked after this. */
    fun close() {
        if (isClosed) return
        use { outbox.disconnected() }
        isClosed = true
        traits = null
        timer?.cancel()
        sweep?.cancel()
        shell.close()
        for (following in threads.values.toList()) {
            following.search.disconnected()
            following.session.close()
        }
        threads.clear()
        left.clear()
    }

    // Commands

    /** The user pressed Send. When this returns, the command is in the store; when it throws, nothing has happened. */
    fun submit(command: NewCommand): String {
        check(!isClosed) { "the environment is closed" }
        return use { outbox.submit(command) }
    }

    /** The user pressed Retry, or Send on a message that had waited too long. */
    fun retry(commandId: String) {
        if (!isClosed) use { outbox.retry(commandId) }
    }

    /** The user wants the same message sent again, one that may have arrived: the identical command. See [Outbox.sendAgain]. */
    fun sendAgain(commandId: String) {
        if (!isClosed) use { outbox.sendAgain(commandId) }
    }

    /** The user takes a command back. False: it may have arrived. See [Outbox.discard]. */
    fun discard(commandId: String): Boolean = !isClosed && use { outbox.discard(commandId) }

    /** What a command waited for may be there now: see [OutboxPorts.ready]. */
    fun lookAgain() {
        if (!isClosed) use { outbox.tick() }
    }

    internal fun reply(commandId: String, reply: OutboxReply) {
        if (!isClosed) use { outbox.reply(commandId, reply) }
    }

    /** Every command that is not done, in the order they were submitted. */
    fun commands(): List<String> = outbox.commands()

    /** Those of one thread, as a list that never changes. */
    fun commands(threadId: String): List<OutboxItem> = outbox.list(threadId)

    /** Null for a command that is not known (any more). */
    fun status(commandId: String): OutboxStatus? = outbox.status(commandId)

    /** It was done and seen, and forgotten. Remembered for the last few. */
    fun isConfirmed(commandId: String): Boolean = outbox.isConfirmed(commandId)

    fun refusal(commandId: String): String? = outbox.refusal(commandId)

    fun command(commandId: String): OutboxCommand? = outbox.command(commandId)

    /** The only way to the outbox. */
    private inline fun <T> use(what: () -> T): T {
        depth++
        try {
            return what()
        } finally {
            if (--depth == 0) used()
        }
    }

    private fun used() {
        while (wanted.isNotEmpty()) {
            val id = wanted.first()
            wanted.remove(id)
            if (traits != null) ports.guarded("open a thread") { lookUp(id) }
        }
        for (following in threads.values.toList()) following.search.update()
        setClock()
        // Not now: this can be inside a call of the very session that is left.
        if (sweep == null && threads.values.any(::isUnused)) sweep = ports.clock.after(0, ::leaveUnused)
    }

    /** What its stream showed before the outbox asked says nothing about what happened since: it is subscribed again. */
    private fun lookUp(threadId: String) {
        val known = threads[threadId] ?: return run { follow(threadId) }
        if (known.isAskedAgain || (known.session.lookUp != LookUp.Synchronized && known.session.lookUp != LookUp.Gone)) return
        known.isAskedAgain = true
        // Not now: this can be inside a call of that very session.
        ports.clock.after(0) {
            known.isAskedAgain = false
            if (threads[threadId] === known && outbox.needsThread(threadId)) known.session.resubscribe()
        }
    }

    private fun isUnused(following: Following) = following.shown == null && !outbox.needsThread(following.threadId)

    private fun leaveUnused() {
        sweep = null
        for (following in threads.values.filter(::isUnused)) leave(following)
    }

    private fun setClock() {
        val at = if (isClosed) null else outbox.wakeAt()
        // The clocks go at their own pace, and a timer is not set anew for that.
        if (timer != null && at != null && at - timerAt in -SLACK..SLACK) return
        timer?.cancel()
        timer = null
        if (at == null) return
        timerAt = at
        timer = ports.clock.after((at - ports.clock.nowMillis()).coerceIn(SHORTEST, LONGEST)) {
            timer = null
            use { outbox.tick() }
        }
    }

    /** Threads are opened after the call in which they were asked for. */
    private inner class Wanting(private val transport: OutboxTransport) : OutboxTransport by transport {
        override fun wantsThread(threadId: String) {
            transport.wantsThread(threadId)
            wanted += threadId
        }

        override fun keptRollback(threadId: String): String? =
            (threads[threadId]?.session?.state ?: left.peek(threadId)?.state)?.data?.thread?.let { it.rollbackRequestId.orEmpty() } ?: rollbacks[threadId]
    }

    private companion object {
        const val SHORTEST = 250L
        const val SLACK = 20L

        /** The time of day can be set. */
        const val LONGEST = 3_600_000L
    }
}
