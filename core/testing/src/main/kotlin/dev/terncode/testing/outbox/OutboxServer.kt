package dev.terncode.testing.outbox

/** Ends the process of the outbox under test at this very point. An Error, so that no `catch (e: Exception)` survives it. */
class SimulatedCrash(where: String) : Error(where)

/** What becomes of the next send. */
enum class Fate {
    Answered, AnswerLost, NeverArrives, Hangs,

    /** The transport throws and the socket breaks: before the frame left, after it arrived. */
    ThrowsUnsent, ThrowsArrived,

    /** The transport throws, the frame is lost and the socket seems to live on. */
    ThrowsSocketStays,

    /** Decision 011. The command is applied, and what T3 does after its commit fails (`Orchestrator.ts` after `commitCommand`). */
    AppliedThenRefused,

    /** The database was busy before the receipt was found: nothing was done, whatever an earlier send did. */
    Busy,

    /** One of the refusals that are decided before T3 looks for a receipt (the provider is disabled, the scope is missing). */
    RefusedEarly;

    val throws: Boolean get() = this == ThrowsUnsent || this == ThrowsArrived || this == ThrowsSocketStays

    /** Whether the server gets the command. */
    val arrives: Boolean get() = this == Answered || this == AnswerLost || this == ThrowsArrived || this == AppliedThenRefused

    val endsSocket: Boolean get() = this == AnswerLost || this == NeverArrives || this == ThrowsUnsent || this == ThrowsArrived

    val isAnswered: Boolean get() = this == Answered || this >= AppliedThenRefused
}

/**
 * The server as S1 measured it: a command id is applied once; the same id again returns the first answer whatever the
 * text; a new command id with a known message id starts another run. [refusesLateAnswers]: an answer to a request that
 * does not wait is refused (T3 `Orchestrator.ts` "Runtime request ... is ..."), and so is a command for a deleted thread.
 *
 * Decision 011: a thread with a [window] shows its newest rows only (`threadHistoryPaging.ts`); a command that was rejected
 * is rejected again by its receipt (`Orchestrator.ts` `replayCommandReceipt`); [now] is the server's clock.
 */
class FakeServer(private val refusesLateAnswers: Boolean = false, private val now: () -> Long = { 0L }) {
    private class Row(val messageId: String, val at: Long)

    private val receipts = HashMap<String, Reply>()
    private val others = HashMap<String, ArrayList<Row>>()
    private val ranAt = HashMap<String, Long>()
    private var sequence = 0L
    private var otherCount = 0
    val runs = ArrayList<OutgoingCommand>()
    val pending = HashMap<String, MutableSet<String>>()

    /** Texts that are refused while the command is planned: a receipt says that it was rejected. */
    val refuse = HashSet<String>()

    /** How the first answer about those reads on the wire. Most of T3's are generic dispatch errors, which are ambiguous. */
    var refusalKind = Refusal.BeforeAnything

    /** Threads that were deleted or never existed: 404. */
    val gone = HashSet<String>()

    /** Threads that a [CreateThread] makes. */
    val unborn = HashSet<String>()

    /** Threads whose stream this client may not follow. */
    val unreadable = HashSet<String>()

    /** How many rows a look-up of a thread shows; a page has as many. */
    val window = HashMap<String, Int>()

    fun isMissing(threadId: String) = threadId in gone || threadId in unborn

    fun handle(command: OutgoingCommand): Reply = when (val known = receipts[command.commandId]) {
        null -> first(command)
        is Reply.Accepted -> known
        is Reply.Refused -> Reply.Refused("Command ${command.commandId} was previously rejected: ${known.message}", Refusal.PreviouslyRejected)
    }

    private fun first(command: OutgoingCommand): Reply {
        if (command.threadId in unborn) return birth(command)
        if (isCreate(command)) return Reply.Refused("Thread ${command.threadId} already exists. Use a new thread id.").also { receipts[command.commandId] = it }
        if (refuse.any { it in command.payload } || refusesLateAnswers && isLate(command)) return Reply.Refused("refused", refusalKind).also { receipts[command.commandId] = it }
        return apply(command)
    }

    private fun isCreate(command: OutgoingCommand) = command.messageId == null && command.payload.startsWith("create")

    /** Any other command for a thread that does not exist is refused before a receipt is written. */
    private fun birth(command: OutgoingCommand): Reply {
        if (!isCreate(command)) return Reply.Refused("No orchestration projection exists for thread ${command.threadId}.")
        unborn -= command.threadId
        return apply(command)
    }

    private fun apply(command: OutgoingCommand): Reply {
        runs += command
        ranAt[command.commandId] = now()
        pending[command.threadId]?.removeIf { it in command.payload }
        return Reply.Accepted(++sequence).also { receipts[command.commandId] = it }
    }

    private fun isLate(command: OutgoingCommand): Boolean {
        if (command.threadId in gone) return true
        return command.payload.startsWith("request-") && pending[command.threadId].orEmpty().none { it in command.payload }
    }

    /** Someone else answers a request. */
    fun answerElsewhere(threadId: String, requestId: String) {
        check(pending.getValue(threadId).remove(requestId)) { "$requestId does not wait" }
    }

    /** Someone else writes [count] messages, the first at [from], [step] apart, by the server's clock. */
    fun others(threadId: String, count: Int, from: Long = now(), step: Long = 1) {
        val rows = others.getOrPut(threadId) { ArrayList() }
        repeat(count) { rows += Row("msg-other-${++otherCount}", from + it * step) }
    }

    private fun rows(threadId: String): List<Row> {
        val ours = runs.filter { it.threadId == threadId }.mapNotNull { run -> run.messageId?.let { Row(it, ranAt[run.commandId] ?: 0) } }
        return (others[threadId].orEmpty() + ours).sortedBy { it.at }
    }

    /** Everything there is. */
    fun facts(threadId: String): ThreadFacts {
        if (isMissing(threadId)) return NOTHING
        return ThreadFacts(rows(threadId).map { it.messageId }.toSet(), pending[threadId].orEmpty().toSet())
    }

    /** What a client sees that has the last [count] rows; all when null. */
    fun facts(threadId: String, count: Int?): ThreadFacts {
        val all = rows(threadId)
        if (count == null || count >= all.size || isMissing(threadId)) return facts(threadId)
        val shown = all.takeLast(count)
        return ThreadFacts(shown.map { it.messageId }.toSet(), pending[threadId].orEmpty().toSet(), isComplete = false, oldestAt = shown.firstOrNull()?.at)
    }

    fun count(threadId: String) = rows(threadId).size

    companion object {
        val NOTHING = ThreadFacts(emptySet(), emptySet())
    }
}
