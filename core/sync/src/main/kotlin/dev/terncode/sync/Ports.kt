package dev.terncode.sync

import dev.terncode.protocol.model.HistoryPage
import dev.terncode.protocol.model.ShellSnapshot
import dev.terncode.protocol.model.ShellThread
import dev.terncode.protocol.model.TurnItem
import dev.terncode.sync.shell.CachedShell
import dev.terncode.sync.shell.ShellChange
import dev.terncode.sync.shell.ShellInput
import dev.terncode.sync.thread.CachedThread
import dev.terncode.sync.thread.ThreadChange
import dev.terncode.sync.thread.ThreadInput

// What the sync core needs from outside. Every `done` and every sink is called on the sync thread of the environment
// (EnvironmentSync.execute), never from inside the call that registered it unless the answer is already there.

/** Wall-clock time, and tasks on the sync thread. */
interface SyncClock {
    fun nowMillis(): Long

    /** Time that only goes forward, also while the device sleeps; from where is not said. */
    fun elapsedMillis(): Long = nowMillis()

    fun after(delayMillis: Long, task: () -> Unit): Cancellable
}

fun interface Cancellable {
    fun cancel()
}

/** Why a stream ended, when it was not us who ended it. */
sealed interface StreamFailure {
    /** A defect on the server. The same cursor would fail the same way. */
    data object Defect : StreamFailure

    /** A value that could not be read. The same cursor would bring it again. */
    data object Unreadable : StreamFailure

    class Refused(val message: String, val authorization: Boolean = false) : StreamFailure
}

interface StreamSink<T> {
    /** In the order of the wire; one call per chunk or per several. */
    fun received(values: List<T>)

    fun failed(failure: StreamFailure)
}

/** `orchestration.subscribeThread`. The flags are those of the official client. */
data class ThreadSubscription(val threadId: String, val afterSequence: Long?, val acceptBounded: Boolean)

/** `orchestration.subscribeShell`. */
data class ShellSubscription(
    val afterSequence: Long?,
    val httpSnapshotFallback: Boolean,
    val knownProjectIdentities: String?,
    val omitIdleSubagents: Boolean,
    val omitOlderSettled: Boolean,
)

/** One open socket at a time. Streams of a socket that closed are ended by [dev.terncode.sync.thread.ThreadSession.disconnected]. */
interface SyncTransport {
    fun subscribeThread(request: ThreadSubscription, sink: StreamSink<ThreadInput>): Cancellable

    fun subscribeShell(request: ShellSubscription, sink: StreamSink<ShellInput>): Cancellable

    /** `orchestration.getTurnItem`; null when it failed, has no such item or took more than ten seconds. */
    fun turnItem(threadId: String, itemId: String, done: (TurnItem?) -> Unit)

    /** `orchestration.getFullThreadDiff`, all up to a turn; null when it failed or took more than half a minute. */
    fun threadDiff(threadId: String, toTurn: Int, done: (ThreadDiff?) -> Unit) = done(null)

    /** `orchestration.getOlderSettledThreads`: the next [limit] (50 at most) below [before], the latest first; null when it failed. */
    fun olderSettled(before: OlderCursor, limit: Int, done: (List<ShellThread>?) -> Unit) = done(null)
}

/** Below this moment, and at it after this id. */
data class OlderCursor(val settledAt: String, val threadId: String?)

/** What a thread has changed, as git writes it: in its own folder, and in the repositories that T3 tracks besides. */
class ThreadDiff(val diff: String, val repositories: List<Repository>) {
    class Repository(val name: String, val folder: String, val diff: String)
}

sealed interface ThreadLoad {
    class Present(val snapshot: ThreadInput.Snapshot) : ThreadLoad

    /** 404: deleted, or not created yet. */
    data object Missing : ThreadLoad

    data object Unavailable : ThreadLoad
}

enum class HistoryView { Full, Conversation, Work }

data class HistoryRequest(val threadId: String, val cursor: String, val throughEntryId: String?, val view: HistoryView)

sealed interface HistoryLoad {
    class Page(val page: HistoryPage) : HistoryLoad

    class Failed(val message: String) : HistoryLoad
}

data class ShellRequest(val omitIdleSubagents: Boolean, val omitOlderSettled: Boolean, val resumeFrom: Long?)

sealed interface ShellLoad {
    class Present(val snapshot: ShellSnapshot) : ShellLoad

    /** The server can replay from the rows the client holds. */
    data object Resumable : ShellLoad

    data object Failed : ShellLoad
}

interface SyncHttp {
    fun thread(threadId: String, done: (ThreadLoad) -> Unit)

    fun history(request: HistoryRequest, done: (HistoryLoad) -> Unit)

    fun shell(request: ShellRequest, done: (ShellLoad) -> Unit): Cancellable

    /** The clock of the server as its answers tell it, and never later than it is. Null: not known. */
    fun serverMillis(): Long? = null
}

/**
 * Writes are queued by the store and done on its own thread; the values are immutable. The change that comes with a save
 * is what may differ from the value saved or loaded before it: never less, sometimes more.
 */
interface SyncStore {
    fun loadThread(threadId: String, done: (CachedThread?) -> Unit)

    fun saveThread(thread: CachedThread, change: ThreadChange)

    fun removeThread(threadId: String)

    fun loadShell(done: (CachedShell?) -> Unit)

    fun saveShell(shell: CachedShell, change: ShellChange)
}

/** Told of errors that were caught because they are not those of a stream: a listener, a store or a task that throws. */
fun interface SyncProblems {
    fun happened(what: String, problem: Throwable)
}

/** Says that something went wrong and of which kind, and no more: a message can have a user's text in it. */
internal object LoggedProblems : SyncProblems {
    override fun happened(what: String, problem: Throwable) = System.err.println("tern sync: $what: ${problem.javaClass.name}")
}

class SyncPorts(
    val transport: SyncTransport,
    val http: SyncHttp,
    val store: SyncStore,
    val clock: SyncClock,
    val problems: SyncProblems = LoggedProblems,
) {
    /** What fails in here is not an error of the stream that led to it. */
    internal inline fun guarded(what: String, step: () -> Unit) {
        try {
            step()
        } catch (e: Exception) {
            problems.happened(what, e)
        }
    }
}
