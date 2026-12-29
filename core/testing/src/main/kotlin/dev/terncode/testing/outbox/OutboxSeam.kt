package dev.terncode.testing.outbox

/**
 * The outbox as the suite sees it: a state machine that is told what happens and reacts by writing to its store and
 * sending through its transport, on the caller's thread, before the call returns. It starts no timers: [tick] is called
 * after every change of the clock, or late (a frozen process).
 *
 * Decision 008: what the user does ([submit], [stop], [retry], [discard]) may throw when the store fails before anything
 * is stored, and then nothing has changed. Everything the outbox is *told* never throws, whatever the store, the
 * transport or the listener do. The members with a body are the second round (T-0104) and the third (decision 011); the
 * older suites do without them.
 */
interface OutboxUnderTest {
    /** The user pressed Send. Returns the command id. When this returns, the command is in the store (008.2). */
    fun submit(intent: Intent): String

    /** The user pressed Stop. As [submit]. */
    fun stop(stop: StopRun): String = laterRound("stop")

    /** The user starts a thread, which is named by the client. As [submit]. 011.7 */
    fun create(create: CreateThread): String = laterRound("create")

    /** The user pressed Retry on [Status.NotDelivered], or Send on a message that is [Status.NotSent]. Nothing for any other command. */
    fun retry(commandId: String)

    /**
     * The user chose "Send the same message again" on [Status.Unknown], also on one that was overtaken: the identical command
     * goes out once more (011.1). Nothing for any other command.
     */
    fun sendAgain(commandId: String): Unit = laterRound("sendAgain")

    /**
     * The user takes a command back (Discard, or Edit, which sends another one with [SendMessage.replaces]). False: refused,
     * because the command may have arrived (008.1). True: it is gone or held, and is never sent again. A command that is held
     * must keep what replaces it from going out until the look-up. Since 011.1 and 011.2 what was sent is not held either: false
     * until a look-up after the last send, and after the last refusal, reaches back past the first send.
     */
    fun discard(commandId: String): Boolean = laterRound("discard")

    /** A socket is open. No thread is synchronized on it yet. */
    fun connected()

    /** The socket is gone. Replies to what was sent on it come late or never. */
    fun disconnected()

    /** The stream of [threadId] reached `synchronized` on the present socket and shows [facts]: a look-up. */
    fun synchronized(threadId: String, facts: ThreadFacts)

    /** A synchronized thread changed and now shows [facts]. They reach further back after a page of its history was loaded. */
    fun observed(threadId: String, facts: ThreadFacts)

    /** The server has no such thread (HTTP 404) or said it was deleted: a completed look-up with an empty result (008.4). */
    fun gone(threadId: String): Unit = laterRound("gone")

    /** The server answers, but does not let this client follow this thread: an authorization refusal (008.4, 011.3). */
    fun cannotLookUp(threadId: String): Unit = laterRound("cannotLookUp")

    /** This look-up failed in any other way (busy, a snapshot that cannot be read, a broken stream). The next may not. 011.3 */
    fun lookUpFailed(threadId: String): Unit = laterRound("lookUpFailed")

    /** The answer to a command. It may be late: for a command that was sent again, given up, taken back or is not known. */
    fun reply(commandId: String, reply: Reply)

    fun tick()

    /** Null for a command the outbox does not know (any more). Only a confirmed or discarded command may be forgotten. */
    fun status(commandId: String): Status?

    /** Every command it knows, in the order they were submitted. */
    fun commands(): List<String>

    /** The commands of one thread in the order they were submitted, as a list that never changes (008.13). */
    fun list(threadId: String): List<ShownCommand> = laterRound("list")

    /** What the server said when it refused the command, as it is kept (011.4). Null when it did not. */
    fun refusal(commandId: String): String? = laterRound("refusal")
}

internal fun laterRound(what: String): Nothing = throw UnsupportedOperationException("$what is part of a later round (T-0104)")

/** Also called after a crash: the new outbox finds in [OutboxPorts.store] what the old one wrote. */
fun interface OutboxFactory {
    fun start(ports: OutboxPorts): OutboxUnderTest
}

class OutboxPorts(
    val transport: OutboxTransport,
    val store: OutboxStore,
    val clock: OutboxClock,
    val ids: OutboxIds,
    val listener: OutboxListener = OutboxListener { _, _ -> },
)

interface OutboxTransport {
    /**
     * Only while connected. The reply comes later through [OutboxUnderTest.reply], or never. It may throw any exception, and
     * then the command may or may not be on its way (008.2).
     */
    fun send(command: OutgoingCommand)

    /** The reply of a command is overdue, measured from its last send (008.3). The owner of the socket closes it. */
    fun replyOverdue(commandId: String) = Unit

    /** The thread should be looked up (again): what it showed before something uncertain happened says nothing about it. */
    fun wantsLookUp(threadId: String) = Unit
}

/** Survives a crash. Each call is one transaction. Any call but [readAll] may throw [StoreFailed], and then has done nothing. */
interface OutboxStore {
    /** Adds the command or replaces it, by command id. */
    fun write(row: StoredCommand)

    /** All of them or none. For an outbox that has to change two commands at once. */
    fun writeAll(rows: List<StoredCommand>)

    fun delete(commandId: String)

    /** In the order the command ids were first written. Throws [RowUnreadable] when one of the rows cannot be read. */
    fun readAll(): List<StoredCommand>

    /** What can be read of every row, in the same order (011.4). Does not throw because of one row. */
    fun keys(): List<RowKey> = readAll().map { RowKey(it.command.commandId, it.command.threadId) }

    /** One row (011.4). Throws [RowUnreadable] for a row that is there and cannot be read (too large for a cursor, damaged). */
    fun read(commandId: String): StoredCommand? = readAll().firstOrNull { it.command.commandId == commandId }
}

data class RowKey(val commandId: String, val threadId: String)

/** The store is well, this row is not. */
class RowUnreadable(commandId: String) : RuntimeException("row $commandId")

/** A submit of more than 200,000 characters of payload (011.4). Any [IllegalArgumentException] will do. */
class CommandTooLong(length: Int) : IllegalArgumentException("$length characters")

/** Disk full, database locked. */
class StoreFailed(what: String) : RuntimeException(what)

/** The socket refuses a frame, or breaks while it is written. */
class TransportFailed(what: String) : RuntimeException(what)

class ListenerFailed : RuntimeException("a listener failed")

fun interface OutboxClock {
    fun nowMillis(): Long

    /** The server's clock, as far as it is known (the `date` of its answers). The phone's may be wrong by any amount. */
    fun serverMillis(): Long? = null
}

/** Every id that goes to the server comes from here, so tests are repeatable. */
fun interface OutboxIds {
    fun next(prefix: String): String
}

/** One call per command that appears, changes its [Status] or disappears, after the change (008.13). It may throw (008.7). */
fun interface OutboxListener {
    fun changed(threadId: String, commandId: String)
}

/** What the user wants, once. Pressing Send twice is two of them, even with the same text. */
sealed interface Wanted {
    val threadId: String
}

sealed interface Submission : Wanted

sealed interface Intent : Submission

/** [replaces]: the command the user took back, with `discard` answering true, to send this one instead. */
data class SendMessage(override val threadId: String, val text: String, val replaces: String? = null) : Intent

data class AnswerRequest(override val threadId: String, val requestId: String, val decision: String) : Intent

/** Not an [Intent], so that a `when` over those still compiles. Nothing in a thread shows that a Stop arrived: only its reply does. */
data class StopRun(override val threadId: String, val runId: String) : Submission

/** Not a [Submission], for the same reason. The payload is `create` and the title. That the thread is there proves it (011.7). */
data class CreateThread(override val threadId: String, val title: String) : Wanted

/**
 * A command as it goes out. [messageId] is set for messages only. [payload] is the body; it must contain the text, the
 * request and the decision, or the run, and it must be the same at every send.
 */
data class OutgoingCommand(val commandId: String, val threadId: String, val messageId: String?, val payload: String)

/** [state] is the outbox's own: whatever it needs to go on after a crash. */
data class StoredCommand(val command: OutgoingCommand, val state: String)

/** A line of [OutboxUnderTest.list]. */
data class ShownCommand(val commandId: String, val status: Status, val payload: String)

/**
 * What a thread shows: the messages in it and the requests that wait for an answer. Unless [isComplete], it shows only its
 * newest rows (T3 `threadHistoryPaging.ts`): all from [oldestAt] on, the server's time of the oldest. Requests that wait are
 * always all there.
 */
data class ThreadFacts(val messageIds: Set<String>, val pendingRequestIds: Set<String>, val isComplete: Boolean = true, val oldestAt: Long? = null)

sealed interface Reply {
    /** The server has a receipt for the command id. That is all it says: the text may be another send's (S1 "Duplicate commands"). */
    data class Accepted(val sequence: Long) : Reply

    data class Refused(val message: String, val kind: Refusal = Refusal.BeforeAnything) : Reply
}

/** 011.2. Which is which on the wire: [dev.terncode.testing.net.T3Refusals]. */
enum class Refusal {
    /** One of those that T3 decides before anything is written. Says nothing about an earlier send of the same command. */
    BeforeAnything,

    /** The server has a receipt that says that this very command was rejected. */
    PreviouslyRejected,

    /** Anything else: the command may have been applied all the same. */
    Ambiguous,
}

/** PLAN.md 4.3 "Uncertain mutations"; the last three are decision 008. For decision 011 see [ThirdRules]. */
enum class Status {
    Queued, InFlight, Acked, Confirmed,

    /** May have arrived. Stays so, also when nothing is sent any more, until a look-up (008.1). */
    Unknown,
    Rejected,

    /** Was perhaps sent, and a look-up after the last send did not find it. */
    NotDelivered,

    /** An answer whose request no longer waits, and whose own acknowledgement was not seen (008.5). */
    AnsweredElsewhere,

    /** Never sent and too old: an answer or a Stop for good, a message until the user taps Send (008.12). */
    NotSent,

    /** The stored row makes no sense (008.6). */
    Unreadable,
}
