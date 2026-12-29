package dev.terncode.testing.outbox

/**
 * Everything around the outbox, and the rules it must keep at every send ([SendRules]). A rule that is broken throws at
 * once, so the stack trace shows the moment. [strict] adds decision 008 ([Invariants]), [third] decision 011 ([ThirdRules]);
 * without them only PLAN.md 4.3 holds.
 */
class OutboxWorld(private val factory: OutboxFactory, internal val strict: Boolean = false, internal val third: Boolean = false) {
    class Sent(val command: OutgoingCommand, val at: Long, val connection: Int)

    private val points = CrashPoints()
    val disk = WorldDisk(this, points)

    /** How much the server's clock is ahead of the phone's. */
    var skew = 0L
    val serverNow get() = now + skew
    val server = FakeServer(refusesLateAnswers = strict) { serverNow }
    val sent = ArrayList<Sent>()
    val overdue = ArrayList<String>()

    /** Changed by a test itself, the clock goes on and nobody calls tick: the process was frozen. */
    var now = 1_000_000_000L
    val fates = ArrayDeque<Fate>()

    /** Every command id the user interface knows of, or would find in the store after a crash. */
    val submitted = LinkedHashMap<String, Wanted>()

    /** How often the user was refused because nothing could be stored, or because the command was too long. */
    var refusals = 0
        private set
    var listenerThrows = false
    var onChange: (commandId: String) -> Unit = {}

    /** Told changes since the test last cleared it. */
    val told = ArrayList<String>()

    /** The crash happens when this many crash points were passed. */
    var crashAt by points::at

    /** What was passed so far, by kind. */
    val crashPoints: List<String> get() = points.passed
    var crashes = 0
        private set

    internal val threads = WorldThreads(this)
    internal val shown get() = threads.shown
    internal var connection = 0
        private set
    internal var isOpen = false
        private set
    internal val rules = SendRules(this)

    /** What the user asks for right now and has no command id yet. */
    internal var entering: Wanted? = null
        private set
    internal val invariants = Invariants(this)
    internal val transport = WorldTransport(this, points)
    private var broken: AssertionError? = null
    private var isStarting = false
    private var idCount = 0

    lateinit var outbox: OutboxUnderTest
        private set

    init { restart() }

    private val clock get() = object : OutboxClock {
        override fun nowMillis() = now

        override fun serverMillis() = serverNow
    }

    private fun restart() {
        isStarting = true
        disk.foundUnreadable.clear()
        outbox = factory.start(OutboxPorts(transport, disk, clock, { prefix -> "$prefix-${++idCount}" }, ::changed))
        isStarting = false
        if (!strict) return
        invariants.forget()
        if (crashes > 0) invariants.restarted()
    }

    /** Runs one thing that happens. After a crash the process starts again without a socket. */
    private fun <T> happens(what: () -> T): T? {
        val result = try {
            what()
        } catch (_: SimulatedCrash) {
            crash()
            return null
        }
        broken?.let { throw it }
        if (strict) invariants.check()
        return result
    }

    /** What the outbox is told. It must not throw. */
    internal fun tell(what: String, call: () -> Unit) {
        happens {
            try {
                call()
            } catch (thrown: RuntimeException) {
                if (strict) throw AssertionError("$what threw $thrown", thrown) else throw thrown
            }
        }
    }

    /** What the user does. Null when it was refused because the store failed. */
    private fun <T> ask(call: () -> T): T? = try {
        call()
    } catch (failed: StoreFailed) {
        if (!strict) throw failed
        refusals++
        null
    } catch (failed: IllegalArgumentException) {
        if (!third) throw failed
        refusals++
        null
    }

    private fun changed(threadId: String, commandId: String) {
        if (isStarting) return
        told += commandId
        if (strict) invariants.told(threadId, commandId)
        onChange(commandId)
        if (listenerThrows) throw ListenerFailed()
    }

    // What the user does

    fun submit(intent: Intent): String? = enter(intent) { outbox.submit(intent) }

    fun stop(stop: StopRun): String? = enter(stop) { outbox.stop(stop) }

    fun create(create: CreateThread): String? {
        server.unborn += create.threadId
        return enter(create) { outbox.create(create) }
    }

    private fun enter(submission: Wanted, call: () -> String): String? {
        val before = disk.ids
        val overtaken = rules.overtake(submission)
        entering = submission
        var refused = false
        val id = happens {
            val id = ask(call)
            refused = id == null
            if (id != null) accept(id, submission) else rules.refused(disk.ids - before, overtaken)
            id
        }
        entering = null
        // The process may have ended after the command was stored and before the user interface heard of it.
        if (id == null && !refused) (disk.ids - before).also { if (it.isEmpty()) rules.refused(it, overtaken) }.forEach { accept(it, submission) }
        settle()
        return id
    }

    private fun accept(id: String, submission: Wanted) {
        submitted[id] = submission
        rules.accept(id, submission.threadId)
        if (disk[id] == null && outbox.status(id) != Status.Confirmed && entering != null) fail("submit returned before $id was stored")
    }

    fun retry(commandId: String) {
        val before = outbox.status(commandId)
        rules.retried(commandId, before)
        happens { ask { outbox.retry(commandId) } ?: checkSame(commandId, before, "Retry") }
        settle()
    }

    fun sendAgain(commandId: String) {
        val before = outbox.status(commandId)
        rules.tapped(commandId, before)
        happens { ask { outbox.sendAgain(commandId) } ?: checkSame(commandId, before, "Send again") }
        settle()
    }

    fun discard(commandId: String): Boolean {
        val before = outbox.status(commandId)
        rules.discarding(commandId, before)
        val done = happens {
            val done = ask { outbox.discard(commandId) } ?: false.also { checkSame(commandId, before, "Discard") }
            rules.discarded(commandId, done)
            done
        }
        // The process ended, and the row is gone or not.
        if (done == null) rules.discarded(commandId, disk[commandId] == null)
        settle()
        return done ?: false
    }

    private fun checkSame(commandId: String, before: Status?, what: String) {
        if (outbox.status(commandId) != before) fail("$what could not be stored, and $commandId changed from $before to ${outbox.status(commandId)}")
    }

    // What the outbox is told

    fun connect() {
        if (isOpen) return
        connection++
        isOpen = true
        tell("connected") { outbox.connected() }
        settle()
    }

    fun disconnect() {
        if (!isOpen) return
        loseSocket()
        tell("disconnected") { outbox.disconnected() }
    }

    private fun loseSocket() {
        isOpen = false
        transport.disconnected()
        threads.forget()
    }

    /** The process ends and starts again. */
    fun crash() {
        crashes++
        loseSocket()
        transport.lost.clear()
        rules.restarted()
        restart()
    }

    /** The stream of [threadId] is subscribed anew and complete, or cannot be. */
    fun synchronize(threadId: String) {
        if (!isOpen) return
        transport.wanted -= threadId
        val facts = threads.subscribed(threadId)
        if (threadId in server.unreadable) {
            tell("cannotLookUp") { outbox.cannotLookUp(threadId) }
            return settle()
        }
        rules.lookedUp(threadId, facts)
        if (server.isMissing(threadId)) tell("gone") { outbox.gone(threadId) } else tell("synchronized") { outbox.synchronized(threadId, facts) }
        settle()
    }

    /** The streams bring what changed on the server; the order against replies is up to the test. */
    fun stream() {
        threads.appeared().forEach(::synchronize)
        for (threadId in shown.keys.toList()) {
            val facts = (if (isOpen) threads.news(threadId) else null) ?: continue
            rules.observed(threadId, facts)
            tell("observed") { outbox.observed(threadId, facts) }
        }
        settle()
    }

    fun answer() {
        while (transport.replies.isNotEmpty() && isOpen) transport.replies.removeFirst().let { (id, reply) -> reply(id, reply) }
    }

    /** The replies of sockets that are gone arrive after all. */
    fun answerLate() {
        while (transport.lost.isNotEmpty()) transport.lost.removeFirst().let { (id, reply) -> reply(id, reply) }
    }

    fun reply(commandId: String, reply: Reply) {
        rules.answered(commandId, reply)
        tell("reply") { outbox.reply(commandId, reply) }
        settle()
    }

    fun advance(millis: Long) {
        now += millis
        tell("tick") { outbox.tick() }
        settle()
    }

    /** A fate that loses the answer also loses the socket, right after the send. */
    internal fun settle() {
        if (transport.isSocketDying) disconnect()
    }

    /** Remembered, so that an outbox that catches everything does not hide it. */
    internal fun fail(what: String): Nothing = throw AssertionError(what).also { if (broken == null) broken = it }

    companion object {
        const val MAX_SENDS = 3
        const val WINDOW = 120_000L
        const val DAY = 86_400_000L

        /** 011.1, 011.3 and 011.6. */
        const val PAGES = 5
        const val FAILING = 30_000L
        const val SETTLING = 30_000L
    }
}
