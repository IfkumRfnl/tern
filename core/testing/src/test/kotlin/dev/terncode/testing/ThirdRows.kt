package dev.terncode.testing

import dev.terncode.testing.outbox.AnswerRequest
import dev.terncode.testing.outbox.CreateThread
import dev.terncode.testing.outbox.OutboxIds
import dev.terncode.testing.outbox.OutgoingCommand
import dev.terncode.testing.outbox.SendMessage
import dev.terncode.testing.outbox.Status
import dev.terncode.testing.outbox.StopRun
import dev.terncode.testing.outbox.Submission
import dev.terncode.testing.outbox.ThreadFacts
import dev.terncode.testing.outbox.Wanted

/** One mistake each, in the order of the rules of decision 011. */
@Suppress("unused")
internal enum class ThirdFault {
    BoundedIsProof, PastTheLastSend, PhoneClock, DiscardsUnproven, NeverProves, IgnoresPages, SendsAgainUnderNewId, NotWhenOvertaken, SendsAgainByItself,
    SendAgainIsRetry, RetryIsSendAgain, UnprovenBlocks, TapIsForgotten, TapForEver,
    EveryRefusalIsFinal, EarlyRefusalOfRepeat, NoRefusalIsFinal, PreviousIsAmbiguous, RejectedForEver, RejectedAgainstAnswer, DiscardsRejected, LiveIsLookUp,
    LookUpOutlivesRefusal, RefusalDropsAck, NoLookUpAfterRefusal,
    FailureIsFinal, FailuresNeverEnd, OfflineIsFailure, FailuresAddUp, AuthorizationWaits, AnyThreadFails, FailureIsAbsence,
    NoLimit, LimitOfT3, OvertakesBeforeLimit, WholeRefusal, RefusalNotKept, ReadsAllRows, DropsRow, StopsAtRow, RewritesRow, RowBlocks,
    AtOnce, FromTheFirstSend, ForgetsLastSend, GoneAtOnce, WaitsForAnotherLookUp,
    CreateNeedsReply, MissingProvesCreate, AnyThreadProvesCreate, CreateProvesMessages, MessageBeforeThread,
    StoreAtEveryEvent, StorePushedByEvents, StoreNoBackOff, StoreNeverAgain, StoreBackOffStays,
    NegativeIsYoung, NegativeAfterRestartOnly, NegativeStopIsYoung, NegativeHourOnly, NegativeMessage;

    val rule: String get() = when {
        this <= TapForEver -> "011.1"
        this <= NoLookUpAfterRefusal -> "011.2"
        this <= FailureIsAbsence -> "011.3"
        this <= RowBlocks -> "011.4"
        this <= WaitsForAnotherLookUp -> "011.6"
        this <= MessageBeforeThread -> "011.7"
        this <= StoreBackOffStays -> "011.8"
        else -> "011.13"
    }
}

internal enum class ThirdKind { Message, Request, Stop, Create }

internal fun thirdKind(wanted: Wanted) = when (wanted) {
    is SendMessage -> ThirdKind.Message
    is AnswerRequest -> ThirdKind.Request
    is StopRun -> ThirdKind.Stop
    is CreateThread -> ThirdKind.Create
}

internal fun OutboxIds.third(wanted: Wanted): OutgoingCommand = when (wanted) {
    is CreateThread -> OutgoingCommand(next("cmd"), wanted.threadId, null, "create ${wanted.title}")
    is Submission -> command(wanted)
}

/** [first] is by the server's clock: the first send of all. [window] is the start of the two minutes, [last] the last send. */
internal data class ThirdSends(val count: Int = 0, val window: Long = 0, val first: Long = 0, val last: Long = 0, val retried: Boolean = false)

internal data class ThirdState(
    val status: Status, val since: Long, val kind: ThirdKind, val requestId: String = "", val sent: ThirdSends = ThirdSends(), val overtaken: Boolean = false, val refusal: String? = null,
) {
    val sends get() = sent.count
    val window get() = sent.window
    val first get() = sent.first
    val last get() = sent.last
    val retried get() = sent.retried

    /** The user asked for it: from now on it counts anew. */
    fun again(now: Long) = copy(status = Status.Unknown, sent = sent.copy(count = 0, window = now, retried = true), overtaken = false)

    fun text() = (listOf("third", status, since, kind, requestId, sends, window, first, last, overtaken, retried) + (refusal?.let { "R$it" } ?: "-")).joinToString("|")

    companion object {
        fun read(text: String): ThirdState? = try {
            val p = text.split("|", limit = 12)
            require(p.size == 12 && p[0] == "third" && (p[11] == "-" || p[11].startsWith("R")))
            ThirdState(
                Status.valueOf(p[1]), p[2].toLong(), ThirdKind.valueOf(p[3]), p[4],
                ThirdSends(p[5].toInt(), p[6].toLong(), p[7].toLong(), p[8].toLong(), p[10].toBooleanStrict()), p[9].toBooleanStrict(), p[11].takeIf { it != "-" }?.drop(1),
            )
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}

internal class ThirdRow(val command: OutgoingCommand, var state: ThirdState) {
    /** Since the last send and the last refusal: it was not in what a look-up showed, on this connection; and that proved it. */
    var unseen = false
    var proven = false
    var lastHere = 0L
    var isReported = false
    val thread get() = command.threadId

    fun forgetLookUp() {
        unseen = false
        proven = false
    }

    fun isIn(facts: ThreadFacts): Boolean = when (state.kind) {
        ThirdKind.Message -> command.messageId in facts.messageIds
        ThirdKind.Request -> state.requestId !in facts.pendingRequestIds
        ThirdKind.Create -> true
        ThirdKind.Stop -> false
    }
}

/** When a store that failed is tried again: fixed at the failure, and later each time. */
internal class StoreWait(private val fault: ThirdFault?, private val now: () -> Long) {
    private var at = 0L
    private var delay = FIRST

    val isOpen: Boolean get() = now() >= at

    fun failed() {
        at = if (fault == ThirdFault.StoreNeverAgain) Long.MAX_VALUE else if (fault == ThirdFault.StoreAtEveryEvent) 0 else now() + delay
        if (fault != ThirdFault.StoreNoBackOff) delay = minOf(delay * 2, LONGEST)
    }

    fun event() {
        if (fault == ThirdFault.StorePushedByEvents && !isOpen) at = now() + delay
    }

    fun worked() {
        at = 0
        if (fault != ThirdFault.StoreBackOffStays) delay = FIRST
    }

    private companion object {
        const val FIRST = 1_000L
        const val LONGEST = 60_000L
    }
}

/** Since when the look-ups of a thread have failed on this connection, and which the server does not let us have. */
internal class LookUpTroubles(private val fault: ThirdFault?, private val now: () -> Long) {
    private val since = HashMap<String, Long>()
    private val barred = HashSet<String>()

    fun failed(threadId: String) { since.getOrPut(if (fault == ThirdFault.AnyThreadFails) "any" else threadId, now) }

    fun barred(threadId: String) { barred += threadId }

    fun worked(threadId: String) {
        barred -= threadId
        if (fault != ThirdFault.FailuresAddUp) since -= threadId
    }

    fun disconnected() {
        barred.clear()
        if (fault != ThirdFault.OfflineIsFailure) since.clear()
    }

    fun isBarred(threadId: String) = threadId in barred

    fun mayGoOn(threadId: String): Boolean {
        if (threadId in barred && fault != ThirdFault.AuthorizationWaits) return true
        val start = since[if (fault == ThirdFault.AnyThreadFails) "any" else threadId] ?: return false
        if (fault == ThirdFault.FailuresNeverEnd) return false
        return fault == ThirdFault.FailureIsFinal || now() - start >= 30_000
    }
}

/** 011.13, for something that was wanted [by] milliseconds in the future. */
internal fun isNegativeTooOld(fault: ThirdFault?, isStart: Boolean, kind: ThirdKind, by: Long): Boolean {
    val isPatient = kind == ThirdKind.Message || kind == ThirdKind.Create
    return when (fault) {
        ThirdFault.NegativeMessage -> true
        ThirdFault.NegativeIsYoung -> false
        ThirdFault.NegativeAfterRestartOnly -> !isPatient && isStart
        ThirdFault.NegativeStopIsYoung -> kind == ThirdKind.Request
        ThirdFault.NegativeHourOnly -> !isPatient && by >= 3_600_000
        else -> !isPatient
    }
}
