package dev.terncode.testing.session

import dev.terncode.testing.golden.RawJson
import dev.terncode.testing.golden.Views
import dev.terncode.testing.outbox.OutboxListener
import dev.terncode.testing.outbox.OutboxStore
import dev.terncode.testing.outbox.OutgoingCommand
import dev.terncode.testing.outbox.StoreFailed
import dev.terncode.testing.outbox.StoredCommand
import dev.terncode.testing.suite.SYNCHRONIZED
import kotlinx.serialization.json.JsonObject

/** What a thread is on the server: a snapshot and the events after it, of which the first [position] have happened. */
open class ServerThread(val snapshot: String, log: List<String> = emptyList()) {
    val log = ArrayList(log)
    var position = 0

    /** It was deleted or never existed. */
    var isGone = false

    /** What a subscription gets instead of its values; null when all is well. */
    var trouble: ((ValueSink) -> Unit)? = null

    private val nextSequence: Long get() = (log.mapNotNull(RawJson::sequence) + RawJson.snapshotSequence(snapshot)!!).max() + 1

    /** Something happens now; [event] gets the next sequence. */
    fun happens(event: (Long) -> String) {
        check(position == log.size) { "the log has a future" }
        log += event(nextSequence)
    }

    /** The page of history before [cursor]; null when there is none. */
    open fun page(cursor: String?): String? = null

    open fun since(sequence: Long?): List<String> {
        val happened = log.take(position)
        return if (sequence == null) listOf(snapshot) + happened else happened.filter { RawJson.sequence(it)!! > sequence }
    }
}

/** One subscription as the server sees it. */
class ServedStream(val threadId: String, val after: Long?, val sink: ValueSink) {
    var isCancelled = false
    var isServed = false
}

/** Everything around one environment. It answers at once unless [holdsAnswers]; streams are served by [settle]. */
class SessionWorld(private val factory: EnvironmentFactory) {
    val threads = HashMap<String, ServerThread>()
    val streams = ArrayList<ServedStream>()
    val saves = ArrayList<Pair<String, String>>()
    val cached = HashMap<String, String>()
    val rows = LinkedHashMap<String, StoredCommand>()
    val sent = ArrayList<OutgoingCommand>()
    val overdue = ArrayList<Pair<String, Long>>()
    var historyPage: String? = null
    var turnItem: String? = null

    /** Answers are kept in [held] until the test gives them. */
    var holdsAnswers = false
    val held = ArrayList<() -> Unit>()

    /** Everything that was ever asked of the cache and the server, but streams. */
    var asks = 0
        private set

    /** When a page was asked for, when a subscription or a thread over HTTP, and when the store failed. */
    val pages = ArrayList<Long>()
    val lookUps = ArrayList<Long>()
    val storeFailures = ArrayList<Long>()
    var storeFails: () -> Boolean = { false }
    var sendFails = false
    var listenerFails = false
    var isConnected = false
        private set
    val clock = WorldClock()
    private var ids = 0

    lateinit var environment: EnvironmentUnderTest
        private set

    init { start() }

    /** The process starts; what was not saved is lost, and the old one does nothing any more. */
    fun start() {
        streams.forEach { it.isCancelled = true }
        clock.forget()
        held.clear()
        isConnected = false
        environment = factory.start(EnvironmentPorts(server, cache, clock, store, { "$it-${++ids}" }, OutboxListener { _, _ -> check(!listenerFails) { "the listener fails" } }))
    }

    private fun answer(give: () -> Unit) {
        asks++
        if (holdsAnswers) held += give else give()
    }

    private val server get() = object : SessionServer {
        override fun subscribe(threadId: String, afterSequence: Long?, sink: ValueSink): Handle {
            check(isConnected) { "subscribed without a socket" }
            lookUps += clock.nowMillis()
            val stream = ServedStream(threadId, afterSequence, sink).also { streams += it }
            return Handle { stream.isCancelled = true }
        }

        override fun thread(threadId: String, done: (ThreadAnswer) -> Unit) {
            lookUps += clock.nowMillis()
            answer { done(if (threads[threadId]?.isGone == true) ThreadAnswer.Missing else ThreadAnswer.Unavailable) }
        }

        override fun history(threadId: String, done: (String?) -> Unit) = history(threadId, null, done)

        override fun history(threadId: String, cursor: String?, done: (String?) -> Unit) {
            pages += clock.nowMillis()
            answer { done(historyPage ?: threads[threadId]?.page(cursor)) }
        }

        override fun turnItem(threadId: String, itemId: String, done: (String?) -> Unit) = answer { done(turnItem) }

        override fun send(command: OutgoingCommand) {
            check(isConnected) { "sent without a socket" }
            sent += command
            check(!sendFails) { "the socket broke" }
        }

        override fun replyOverdue(commandId: String) {
            overdue += commandId to clock.nowMillis()
        }
    }

    private val cache get() = object : SessionCache {
        override fun load(threadId: String, done: (String?) -> Unit) = answer { done(cached[threadId]) }

        override fun save(threadId: String, text: String) {
            saves += threadId to text
            cached[threadId] = text
        }

        override fun remove(threadId: String) {
            saves += threadId to ""
            cached.remove(threadId)
        }
    }

    private val store get() = object : OutboxStore {
        private fun check() {
            if (!storeFails()) return
            storeFailures += clock.nowMillis()
            throw StoreFailed("the store fails")
        }

        override fun write(row: StoredCommand) = writeAll(listOf(row))

        override fun writeAll(rows: List<StoredCommand>) {
            check()
            for (row in rows) this@SessionWorld.rows[row.command.commandId] = row
        }

        override fun delete(commandId: String) {
            check()
            rows.remove(commandId)
        }

        override fun readAll() = rows.values.toList()
    }

    fun connect() {
        connectQuietly()
        settle()
    }

    /** The subscriptions arrive and the server has not answered yet. */
    fun connectQuietly() {
        isConnected = true
        environment.connected()
    }

    fun disconnect() {
        isConnected = false
        streams.forEach { it.isCancelled = true }
        environment.disconnected()
    }

    fun open(threadId: String, watcher: ThreadWatcher = ThreadWatcher { }): SessionUnderTest = environment.open(threadId, watcher)

    val openStreams: List<ServedStream> get() = streams.filter { !it.isCancelled }

    /** Serves every subscription the server has not seen yet, until there is none. */
    fun settle() {
        repeat(20) {
            val next = openStreams.filter { !it.isServed }.ifEmpty { return }
            next.forEach(::serve)
        }
        throw AssertionError("it subscribes again and again: ${streams.size} times")
    }

    private fun serve(stream: ServedStream) {
        stream.isServed = true
        val thread = threads.getValue(stream.threadId)
        if (thread.isGone) return stream.sink.failed("Thread ${stream.threadId} was not found")
        thread.trouble?.let { return it(stream.sink) }
        stream.sink.received(thread.since(stream.after))
        if (!stream.isCancelled) stream.sink.received(listOf(SYNCHRONIZED))
    }

    /** The next events of the log happen, and every stream that is served brings them. [garble] spoils the text on the wire. */
    fun happen(threadId: String, count: Int = 1, garble: (String) -> String = { it }) {
        val thread = threads.getValue(threadId)
        val values = thread.log.subList(thread.position, thread.position + count).map(garble)
        thread.position += count
        for (stream in openStreams.filter { it.isServed && it.threadId == threadId }) if (!stream.isCancelled) stream.sink.received(values)
    }

    /** As [happen], and the event [at] of these cannot be applied. */
    fun happenWithPoison(threadId: String, count: Int, at: Int) {
        val thread = threads.getValue(threadId)
        val values = thread.log.subList(thread.position, thread.position + count)
        thread.position += count
        for (stream in openStreams.filter { it.isServed && it.threadId == threadId }) if (!stream.isCancelled) stream.sink.receivedWithPoison(values, at)
    }

    /** Something new happens in a thread that has no future yet. */
    fun append(threadId: String, event: (Long) -> String) {
        threads.getValue(threadId).happens(event)
        happen(threadId)
    }

    /** Time passes and the server answers whatever is asked meanwhile. */
    fun pass(seconds: Int) = repeat(seconds) {
        clock.advance(1_000)
        if (isConnected) settle()
    }

    companion object {
        /** The cursor and everything a user would see but the connection. */
        fun shown(session: SessionUnderTest): Pair<Long, String> =
            session.cursor() to JsonObject(Views.normalize(session.view()).filterKeys { it != "sync" }).toString()
    }
}

/** Tasks run when a test moves the clock, in the order they are due. */
class WorldClock : SessionClock {
    private class Task(val at: Long, val run: () -> Unit) { var isCancelled = false }

    private val tasks = ArrayList<Task>()
    private var now = 1_750_000_000_000L

    /** How much the server's clock is ahead. */
    var skew = 0L

    override fun nowMillis() = now

    override fun serverMillis() = now + skew

    override fun after(delayMillis: Long, task: () -> Unit): Handle {
        val scheduled = Task(now + delayMillis, task).also { tasks += it }
        return Handle { scheduled.isCancelled = true }
    }

    fun forget() = tasks.clear()

    fun advance(millis: Long) {
        val end = now + millis
        repeat(10_000) {
            val next = tasks.filter { !it.isCancelled && it.at <= end }.minByOrNull { it.at }
            if (next == null) {
                now = end
                return
            }
            tasks.remove(next)
            now = maxOf(now, next.at)
            next.run()
        }
        throw AssertionError("10,000 tasks in $millis ms")
    }
}
