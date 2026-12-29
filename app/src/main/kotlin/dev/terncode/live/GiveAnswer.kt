package dev.terncode.live

import dev.terncode.feature.composer.model.Decision
import dev.terncode.feature.composer.model.RequestAnswer
import dev.terncode.feature.composer.sync.Payloads
import dev.terncode.feature.composer.sync.SentCommands
import dev.terncode.feature.inbox.model.AnswerPhase
import dev.terncode.feature.inbox.model.RowRequest
import dev.terncode.feature.inbox.sync.ShellRows
import dev.terncode.net.KnownRoute
import dev.terncode.net.RouteKind
import dev.terncode.sync.outbox.OutboxItem
import dev.terncode.sync.outbox.OutboxStatus
import dev.terncode.sync.shell.ShellStatus
import dev.terncode.sync.Route

/** A tap on Allow or Deny of a row, on its way to the machine. */
internal class RowTap(val machine: Machine, val threadId: String, val seen: RowRequest, val decision: Decision) {
    /** The machine is there, its rows are its own, and this one still waits with that request. */
    val isAsked: Boolean
        get() = machine.isOnline && machine.shell.status == ShellStatus.Live &&
            machine.shell.data?.threads?.firstOrNull { it.id == threadId }?.pendingRuntimeRequest?.let { it.id == seen.id && ShellRows.kindOf(it.kind) == seen.kind } == true
}

/** On the sync thread. [heard] is told on every path. */
internal fun answerRow(tap: RowTap, notice: (String) -> Unit, heard: (AnswerPhase) -> Unit) {
    fun give() = heard(if (giveAnswer(tap.machine, tap.threadId, tap.seen.id, RequestAnswer.Decided(tap.decision), notice) == Given.Failed) AnswerPhase.NotSent else AnswerPhase.Open)
    when {
        !tap.isAsked -> heard(AnswerPhase.NotSent)
        tap.decision == Decision.Decline -> give()
        else -> SeenCheck(tap.machine, tap.threadId, tap.seen) { isSame -> if (isSame && tap.isAsked) give() else heard(AnswerPhase.NotSent) }.start()
    }
}

/** [Stands]: an earlier one is, or may be, on its way. */
internal enum class Given { Stored, Stands, Failed }

/**
 * An answer, on the sync thread. One that is known not to have arrived makes way for the new one; while one may have
 * arrived, or is on its way, there is no second (decision 008).
 */
internal fun giveAnswer(machine: Machine, threadId: String, requestId: String, answer: RequestAnswer, notice: (String) -> Unit): Given {
    val earlier = machine.commands(threadId).filter { SentCommands.head(it)?.requestId == requestId }
    return try {
        // Whether an ended one may go is the outbox's word: it looks first (decision 011.2).
        val stands = earlier.filter { it.status !in ENDED_WITHOUT || !machine.discard(it.command.commandId) }
        if (stands.isNotEmpty()) {
            if (stands.any { it.status in ENDED_WITHOUT }) notice("The machine is being asked about the last answer")
            return Given.Stands
        }
        machine.submit(Payloads.answer(threadId, requestId, answer))
        Given.Stored
    } catch (_: Exception) {
        notice("The answer could not be saved. Try again")
        Given.Failed
    }
}

private val ENDED_WITHOUT = setOf(OutboxStatus.NotSent, OutboxStatus.NotDelivered, OutboxStatus.Rejected)

/** The threads with a message that waits for the user, and what their rows say. Sync thread. */
internal fun troublesOf(machine: Machine): Map<String, String> = machine.commandsByThread().mapNotNull { (thread, items) ->
    items.firstNotNullOfOrNull { if (SentCommands.isMessage(it)) troubleOf(it) else null }?.let { thread to it }
}.toMap()

/** Threads with a message of this phone that waits to go (T3's offline outbox `queuedThreadKeys`). */
internal fun queuedOf(machine: Machine): Set<String> = machine.commandsByThread().filter { (_, items) ->
    items.any { SentCommands.isMessage(it) && it.status == OutboxStatus.Queued }
}.keys

private fun troubleOf(item: OutboxItem): String? = when (item.status) {
    OutboxStatus.NotDelivered -> if (item.mayHaveArrived) "May have been delivered. Open to see" else "Not delivered. Open to retry"
    OutboxStatus.NotSent -> "Not sent. Open to send"
    OutboxStatus.Rejected -> if (item.mayHaveArrived) "May have been delivered. Open to see" else "Refused. Open to see"
    OutboxStatus.Unreadable -> "A message cannot be read. Open to see"
    else -> null
}

internal fun routeName(route: Route) = when (KnownRoute(route.address, KnownRoute.sourceOf(route) ?: KnownRoute.DIRECT).kind) {
    RouteKind.Loopback -> "Loopback"
    RouteKind.Lan -> "LAN"
    RouteKind.Tailnet -> "Tailnet"
    RouteKind.Public -> "Direct"
    RouteKind.Connect -> "T3 Connect"
    null -> ""
}
