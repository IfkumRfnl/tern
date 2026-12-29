package dev.terncode.live

import dev.terncode.feature.composer.model.AnswerState
import dev.terncode.feature.composer.sync.SentCommands
import dev.terncode.feature.inbox.model.AnswerPhase
import dev.terncode.feature.inbox.model.RowAnswer
import dev.terncode.feature.inbox.model.RowRequest
import dev.terncode.feature.inbox.sync.EnvironmentRows.Wanted
import dev.terncode.feature.inbox.sync.RequestAnswered
import dev.terncode.sync.Cancellable
import dev.terncode.sync.outbox.OutboxItem
import dev.terncode.sync.outbox.OutboxStatus
import dev.terncode.sync.thread.ThreadStatus

/** What became of the answers of one machine's rows: the outbox's word, and before it has one that of the tap. Of the lane. */
internal class RowAnswers {
    private class Tap(val requestId: String, val allow: Boolean, val number: Long, var phase: AnswerPhase)

    private val taps = HashMap<String, Tap>()
    private var stored: Map<String, List<RequestAnswered>> = emptyMap()

    fun tapped(threadId: String, requestId: String, allow: Boolean, number: Long) {
        taps[threadId] = Tap(requestId, allow, number, AnswerPhase.Going)
    }

    /** What became of the tap; [AnswerPhase.Open]: the outbox speaks for it from now on. */
    fun heard(threadId: String, number: Long, phase: AnswerPhase) {
        taps[threadId]?.takeIf { it.number == number }?.phase = phase
    }

    fun stored(next: Map<String, List<RequestAnswered>>) {
        stored = next
    }

    /** By thread. [pending]: the request that a thread waits with now; what was answered before it is forgotten. */
    fun shown(pending: (threadId: String) -> String?): Map<String, RequestAnswered> {
        val out = HashMap<String, RequestAnswered>()
        for (id in taps.keys + stored.keys) {
            val request = pending(id)
            val tap = taps[id]?.takeIf { it.requestId == request }
            if (tap == null) taps.remove(id)
            if (request != null) answer(stored[id]?.lastOrNull { it.requestId == request }?.answer, tap)?.let { out[id] = RequestAnswered(request, it) }
        }
        return out
    }

    private fun answer(stored: RowAnswer?, tap: Tap?): RowAnswer? = when {
        tap == null -> stored
        stored != null && (stored.stands || tap.phase == AnswerPhase.Open) -> stored.copy(tap = tap.number)
        else -> RowAnswer(tap.phase, tap.allow, tap.number)
    }

    companion object {
        /** On the sync thread. */
        fun of(machine: Machine): Map<String, List<RequestAnswered>> =
            machine.commandsByThread().mapValues { (_, items) -> items.mapNotNull { answered(it, items, machine.isOnline) } }.filterValues { it.isNotEmpty() }

        private fun answered(item: OutboxItem, items: List<OutboxItem>, isOnline: Boolean): RequestAnswered? {
            val head = SentCommands.head(item) ?: return null
            val request = head.requestId ?: return null
            if (SentCommands.answerTo(items, request) !== item) return null
            return RequestAnswered(request, RowAnswer(phaseOf(item, SentCommands.answered(items, request, isOnline)), head.decision?.startsWith("accept") == true))
        }

        private fun phaseOf(item: OutboxItem, state: AnswerState): AnswerPhase = when (state) {
            AnswerState.Open -> AnswerPhase.Refused
            AnswerState.Sending -> AnswerPhase.Going
            AnswerState.Waiting -> AnswerPhase.Waiting
            AnswerState.Sent -> if (item.status == OutboxStatus.AnsweredElsewhere) AnswerPhase.Over else AnswerPhase.Given
            AnswerState.Unknown -> AnswerPhase.NotConfirmed
            AnswerState.NotSent -> AnswerPhase.NotSent
            AnswerState.NotDelivered -> AnswerPhase.NotDelivered
        }
    }
}

/**
 * Whether a thread still asks what stood on its row: looked at anew, because a row is not followed and what is remembered of
 * a thread can be old. [done] is called once, also when the machine goes or says nothing. Sync thread.
 */
internal class SeenCheck(private val machine: Machine, private val threadId: String, private val seen: RowRequest, private val done: (Boolean) -> Unit) {
    private var watch: ThreadHub.Watch? = null
    private var timer: Cancellable? = null
    private var isAsked = false
    private var isOver = false

    fun start() {
        timer = machine.sync.after(LIMIT) { over(false) }
        val opened = machine.hub.watch(threadId) { state, _ -> if (isAsked && state.status == ThreadStatus.Live) look() else if (state.status == ThreadStatus.Deleted) over(false) }
        if (isOver) return opened.close()
        watch = opened
        // Subscribed again: until this has caught up the thread is not called live.
        machine.hub.session(threadId)?.resubscribe()
        isAsked = true
        look()
    }

    private fun look() {
        val state = watch?.state ?: return
        if (isOver || state.status != ThreadStatus.Live) return
        // One that has not heard of the request yet may still.
        val text = RequestTexts.textOf(state, Wanted(threadId, seen.id)) ?: return
        over(text.kind == seen.kind && text.text == seen.command.orEmpty())
    }

    private fun over(isSame: Boolean) {
        if (isOver) return
        isOver = true
        timer?.cancel()
        watch?.close()
        done(isSame)
    }

    private companion object {
        const val LIMIT = 10_000L
    }
}
