package dev.terncode.testing

import dev.terncode.testing.outbox.AnswerRequest
import dev.terncode.testing.outbox.OutboxIds
import dev.terncode.testing.outbox.OutgoingCommand
import dev.terncode.testing.outbox.SendMessage
import dev.terncode.testing.outbox.Status
import dev.terncode.testing.outbox.StopRun
import dev.terncode.testing.outbox.Submission
import dev.terncode.testing.outbox.ThreadFacts

/** One mistake each. The first line is the first round, the rest decision 008. */
@Suppress("unused")
internal enum class OutboxFault {
    NewCommandId, SendBeforeStore, NoLimit, NoWindow, NoResync, TwoInFlight, KeepsGoingWhenOvertaken, ForgetsCount, AckIsConfirmed, EditKeepsId,
    GivesUpBlind, DiscardsUncertain, ConnectionIsLookUp, RetryHasNoClock, IgnoresMissing, MissingConfirms, NoWayOutUnreadable, RetriesEverything,
    SubmitThrows, ThrowIsRefusal, OverdueFromFirst, LateReplyIgnored, LateReplyThrows,
    KeepsWhatWasNotStored, OvertakesBeforeStored, SendsAfterFailedWrite, CountsFailedWrite, StopsAtFailedDisconnect, DiscardsInMemory,
    ListenerEscapes, SilentOnDisconnect, TellsBefore, TellsEverything, TellsEveryTick, LiveList, ListOfAll,
    ElsewhereIsConfirmed, ElsewhereWhileWaiting, AnswersTwice,
    DropsDamaged, DamagedIsQueued, DamagedIsConfirmed, DamagedBlocks, DamagedThrows, DamagedIsRewritten, DamagedStays,
    SendsOldAnswers, SendsOldMessages, AgeFromStart, OldMessagesBlock, TapIsNewMessage, SentIsNotSent;

    companion object {
        val FIRST_ROUND = entries.filter { it <= EditKeepsId }
    }
}

internal fun OutboxIds.command(wanted: Submission): OutgoingCommand {
    val id = next("cmd")
    return when (wanted) {
        is SendMessage -> OutgoingCommand(id, wanted.threadId, next("msg"), wanted.text)
        is AnswerRequest -> OutgoingCommand(id, wanted.threadId, null, "${wanted.requestId} ${wanted.decision}")
        is StopRun -> OutgoingCommand(id, wanted.threadId, null, "stop ${wanted.runId}")
    }
}

internal enum class Kind {
    Message, Request, Stop;

    companion object {
        fun of(wanted: Submission) = when (wanted) { is SendMessage -> Message; is AnswerRequest -> Request; is StopRun -> Stop }

        fun of(command: OutgoingCommand) = if (command.messageId != null) Message else Request
    }
}

internal data class RowState(
    val status: Status, val since: Long, val kind: Kind, val requestId: String, val sends: Int = 0, val firstAt: Long = 0, val overtaken: Boolean = false,
) {
    fun text() = listOf("toy", status, since, kind, requestId, sends, firstAt, overtaken, "end").joinToString("|")

    companion object {
        fun read(text: String): RowState? = try {
            val parts = text.split('|')
            require(parts.size == 9 && parts[0] == "toy" && parts[8] == "end")
            RowState(Status.valueOf(parts[1]), parts[2].toLong(), Kind.valueOf(parts[3]), parts[4], parts[5].toInt(), parts[6].toLong(), parts[7].toBooleanStrict())
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}

internal class ToyRow(val command: OutgoingCommand, var state: RowState) {
    /** Not there when it was looked up after the last send; on this connection. */
    var absent = false
    var absentNow = false
    var lastAt = 0L
    var isReported = false

    fun found(absent: Boolean) {
        this.absent = absent
        absentNow = absent
    }

    fun sent(now: Long) {
        found(absent = false)
        lastAt = now
        isReported = false
    }

    fun isIn(facts: ThreadFacts): Boolean = when (state.kind) {
        Kind.Message -> command.messageId in facts.messageIds
        Kind.Request -> state.requestId !in facts.pendingRequestIds
        Kind.Stop -> false
    }
}
