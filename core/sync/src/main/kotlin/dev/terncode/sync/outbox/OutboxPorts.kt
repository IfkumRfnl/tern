package dev.terncode.sync.outbox

/**
 * Called on the environment's sync thread; must not call back into the outbox before it returns. Whatever it throws ends
 * here: a send that throws may have arrived.
 */
interface OutboxTransport {
    /** Only while connected. The reply comes later through [Outbox.reply], or never. */
    fun send(command: OutboxCommand)

    /**
     * The outbox cannot go on in this thread before its stream is synchronized: subscribe to it, whether it is shown or
     * not, and again if it was synchronized already. Asked again and again until it is.
     */
    fun wantsThread(threadId: String) {}

    /** No reply for long after the last send, on a socket that looks alive. Close it: the command is then uncertain and is looked up. */
    fun replyOverdue(commandId: String) {}

    /** The last rollback of a thread as it was kept, "" for none. Null: nothing was kept. Asked at a first send while the thread is not synchronized. */
    fun keptRollback(threadId: String): String? = null
}

/**
 * Each call is one transaction that has happened when it returns. A call that throws has done nothing. The order of
 * [readAll] and [keys] is that of the first write.
 */
interface OutboxStore {
    /** Adds rows or replaces them, by command id. All of them or none. */
    fun writeAll(rows: List<OutboxRow>)

    fun delete(commandId: String)

    fun readAll(): List<OutboxRow>

    /** What can be read of every row, whatever is wrong with the rest of it. */
    fun keys(): List<OutboxKey> = readAll().map { OutboxKey(it.command.commandId, it.command.threadId) }

    /** One row; null when there is none. Throws when it is there and cannot be read, which says nothing about the others. */
    fun read(commandId: String): OutboxRow? = readAll().firstOrNull { it.command.commandId == commandId }
}

data class OutboxKey(val commandId: String, val threadId: String)

/** One call for each command that appeared, changed its status, can be taken back from now on, or is gone, after the change. It may read the outbox. */
fun interface OutboxListener {
    fun changed(threadId: String, commandId: String)
}

class OutboxPorts(
    val transport: OutboxTransport,
    val store: OutboxStore,
    val nowMillis: () -> Long,
    val nextId: (prefix: String) -> String,
    val listener: OutboxListener = OutboxListener { _, _ -> },
    /** What was caught: a listener or a transport that throws, a store that cannot write. */
    val problem: (what: String, Exception) -> Unit = { _, _ -> },
    /** The clock of the server, and never later than it is. Null while it is not known: then only a whole history proves that something is absent. */
    val serverMillis: () -> Long? = { null },
    /** Time that only goes forward, also while the device sleeps. What happens within one process is measured by it; a restart has only [nowMillis]. */
    val elapsedMillis: () -> Long = nowMillis,
    /**
     * The body of a command that was never sent, as it goes out: stored before the first send, and the same at every send after
     * it. Null: not yet, something it names is still on its way ([Outbox.tick] asks again). Then what the user asks for at once
     * (Stop, an answer) goes past it, and nothing else does.
     */
    val ready: (OutboxCommand) -> String? = { it.payload },
)

/** A command as it goes out, the same at every send. */
data class OutboxCommand(val commandId: String, val threadId: String, val messageId: String?, val payload: String)

/** [state] is the outbox's own. */
data class OutboxRow(val command: OutboxCommand, val state: String)

/**
 * A line of [Outbox.list]. [refusal] is why the server refused it. [canDiscard]: [Outbox.discard] would do it now.
 * [mayHaveArrived]: whoever discards it, or sends it anew, must be told that it may have been delivered; a Stop that is
 * `NotDelivered` and may have arrived is "not confirmed".
 */
data class OutboxItem(
    val command: OutboxCommand,
    val status: OutboxStatus,
    val refusal: String?,
    val canDiscard: Boolean = false,
    val mayHaveArrived: Boolean = false,
)

/** How it shows in the thread that a command was done. */
sealed interface Effect {
    /** The message is there. */
    data object Message : Effect

    /** The request waits no longer. */
    data class Request(val requestId: String) : Effect

    /** The thread is there: the command makes it, under an id that nobody else has. */
    data object Create : Effect

    /** It does not: the server's receipt is all there is. */
    data object Receipt : Effect
}

/**
 * What the user wants, once. [payload] builds the body from the ids the outbox gives it; it is called once. [isUrgent]:
 * when it could not be sent for two minutes it is not sent any more (an answer, an approval, Stop). Anything else is sent
 * for a day.
 */
class NewCommand(
    val threadId: String,
    val effect: Effect,
    val isUrgent: Boolean = effect is Effect.Request || effect == Effect.Receipt,
    val payload: (commandId: String, messageId: String?) -> String,
)

/** In characters (UTF-16 units, as T3 counts them). */
object OutboxLimits {
    /** The body of any command. A larger one is refused by [Outbox.submit]. */
    const val COMMAND = 200_000

    /** T3's own limit for the text of a message. The screen refuses a longer one and names it. */
    const val TEXT = 120_000

    /** Of what the server says when it refuses. */
    const val REFUSAL = 2_000
}

/** Nothing has happened. */
class CommandTooLong(val length: Int, val limit: Int) : IllegalArgumentException("$length characters, and $limit are the most")

/** What a synchronized thread shows. Asked only about the outbox's own commands. */
interface ThreadFacts {
    /** The sequence of the last value the thread has applied. */
    val sequence: Long

    fun hasMessage(messageId: String): Boolean

    fun isPending(requestId: String): Boolean

    /**
     * Whether a message that came in since [serverMillis] would be among those [hasMessage] knows. Null: since ever. That
     * the stream is synchronized is no reason: it shows the newest rows only.
     */
    fun showsAllSince(serverMillis: Long?): Boolean

    /** Which rollback the thread had last, "" if none: what it took away is in no history. */
    val rollback: String get() = ""
}

/** What a refusal says about the command (docs/decisions/011.2). Which is which on the wire: `Refusals` in data/net. */
enum class RefusalKind {
    /** Decided before the server writes anything. Says nothing about an earlier send of the same command. */
    BeforeAnything,

    /** The server has a receipt that says that this very command was rejected. */
    PreviouslyRejected,

    /** Anything else: it may have been done all the same. */
    Ambiguous,
}

sealed interface OutboxReply {
    /** The server has a receipt for the command id. */
    data class Accepted(val sequence: Long) : OutboxReply

    data class Refused(val message: String, val kind: RefusalKind = RefusalKind.BeforeAnything) : OutboxReply
}

/** PLAN.md 4.3 "Uncertain mutations", docs/decisions/008 and 011. */
enum class OutboxStatus {
    Queued, InFlight, Acked,

    /** Done and seen. Only in rows that could not be deleted: a confirmed command is forgotten. */
    Confirmed,

    /** May have arrived. Stays so, also when nothing is sent any more, until a look-up reaches back past its first send. */
    Unknown,

    /** The server said no, and means this very command. A message that is seen after all, or a later acceptance, ends it. */
    Rejected,

    /** A look-up after the last send, that reaches back past the first one, did not find it. */
    NotDelivered,

    /** An answer whose request no longer waits and whose own acknowledgement was not seen: "Answered", by whom is not known. */
    AnsweredElsewhere,

    /** Never sent and too old. An urgent command for good, any other until the user taps Retry. */
    NotSent,

    /** The stored row makes no sense, or cannot be read. It is shown and kept until the user drops it, and nothing else. */
    Unreadable,
}
