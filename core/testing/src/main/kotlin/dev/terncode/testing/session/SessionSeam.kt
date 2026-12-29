package dev.terncode.testing.session

import dev.terncode.testing.outbox.CreateThread
import dev.terncode.testing.outbox.Intent
import dev.terncode.testing.outbox.OutboxIds
import dev.terncode.testing.outbox.OutboxListener
import dev.terncode.testing.outbox.OutboxStore
import dev.terncode.testing.outbox.OutgoingCommand
import dev.terncode.testing.outbox.Reply
import dev.terncode.testing.outbox.Status
import dev.terncode.testing.outbox.laterRound

/**
 * The sync of one environment for the life of one process: the threads that are open and the outbox, which looks threads
 * up by itself. One thread, nothing happens by itself: time moves when [SessionClock] does. Values, pages and items are the
 * raw JSON of the wire; whoever implements this decodes them, and a value that cannot be decoded is a stream failure.
 *
 * Only [submit], [retry] and [discard] may throw, and only when the store failed before anything was stored.
 */
interface EnvironmentUnderTest {
    /** A socket is open. The server pages thread snapshots, so a cold open may ask for one over the socket. */
    fun connected()

    fun disconnected()

    /** A session of the thread that is still open is replaced: it behaves as if it had been closed (008.11). */
    fun open(threadId: String, watcher: ThreadWatcher): SessionUnderTest

    fun submit(intent: Intent): String

    /** As [submit]. 011.7 */
    fun create(create: CreateThread): String = laterRound("create")

    fun retry(commandId: String)

    /** "Send the same message again". 011.1 */
    fun sendAgain(commandId: String): Unit = laterRound("sendAgain")

    fun discard(commandId: String): Boolean

    /** The server's answer to a command, perhaps late. */
    fun reply(commandId: String, reply: Reply)

    fun status(commandId: String): Status?
}

/** One session and nothing around it that could hide what it still says after its end (the six faults of T-0104b that only its own tests caught). */
interface LoneSessionUnderTest : SessionUnderTest {
    fun connected()

    fun disconnected()
}

/** Opens it. Of the ports, the outbox's are not used. */
fun interface LoneSessionFactory {
    fun open(ports: EnvironmentPorts, threadId: String, watcher: ThreadWatcher): LoneSessionUnderTest
}

/** Told after every change of what a session shows. It may throw (008.7). */
fun interface ThreadWatcher {
    fun changed()
}

interface SessionUnderTest {
    /** This session and no other one of the same thread. What it has committed may be saved before this returns, nothing after it. */
    fun close()

    fun cursor(): Long

    /** As `StreamUnderTest.view`. */
    fun view(): String

    /** What the user would read about the stream; null when all is well. */
    fun error(): String?

    fun loadEarlier()

    /** After Stop: asks the server about every item that still runs. */
    fun reconcilePendingWork()
}

/** Also called after the process ended: the cache and the store have what was written. */
fun interface EnvironmentFactory {
    fun start(ports: EnvironmentPorts): EnvironmentUnderTest
}

class EnvironmentPorts(
    val server: SessionServer,
    val cache: SessionCache,
    val clock: SessionClock,
    val store: OutboxStore,
    val ids: OutboxIds,
    val listener: OutboxListener,
)

/** Answers come during the call, later, after the session that asked was closed, or never. */
interface SessionServer {
    /** Null: from a snapshot. The values come in [sink] until [Handle.cancel], and some may come after it. */
    fun subscribe(threadId: String, afterSequence: Long?, sink: ValueSink): Handle

    /** The thread over HTTP. The world only ever says [ThreadAnswer.Missing] or [ThreadAnswer.Unavailable]. */
    fun thread(threadId: String, done: (ThreadAnswer) -> Unit)

    /** The page before the window; null when it could not be had. */
    fun history(threadId: String, done: (String?) -> Unit)

    /** The page before [cursor], which a snapshot or the page before gave. */
    fun history(threadId: String, cursor: String?, done: (String?) -> Unit) = history(threadId, done)

    /** `orchestration.getTurnItem`; null when it could not be had. */
    fun turnItem(threadId: String, itemId: String, done: (String?) -> Unit)

    /** Only while connected. May throw; then the command may or may not be on its way. */
    fun send(command: OutgoingCommand)

    /** The owner of the socket closes it. */
    fun replyOverdue(commandId: String)
}

enum class ThreadAnswer { Missing, Unavailable }

interface ValueSink {
    fun received(values: List<String>)

    /** The server refused the subscription or the stream broke. */
    fun failed(message: String)

    /** The server does not let this client follow the thread (T3 `EnvironmentAuthorizationError`). */
    fun unauthorized(message: String) = failed(message)

    /** As [received]; the value at [at] can be decoded, and whatever applies it falls over. */
    fun receivedWithPoison(values: List<String>, at: Int): Unit = laterRound("receivedWithPoison")
}

fun interface Handle {
    fun cancel()
}

/** What is saved is the core's own text. The saved text may be read in another process. */
interface SessionCache {
    fun load(threadId: String, done: (String?) -> Unit)

    fun save(threadId: String, text: String)

    fun remove(threadId: String)
}

interface SessionClock {
    fun nowMillis(): Long

    /** As `OutboxClock.serverMillis`. */
    fun serverMillis(): Long? = null

    fun after(delayMillis: Long, task: () -> Unit): Handle
}
