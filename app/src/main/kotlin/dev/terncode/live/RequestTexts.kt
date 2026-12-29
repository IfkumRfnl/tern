package dev.terncode.live

import dev.terncode.feature.composer.model.ApprovalRequest
import dev.terncode.feature.composer.model.PendingRequest
import dev.terncode.feature.composer.model.QuestionsRequest
import dev.terncode.feature.composer.model.offersAllow
import dev.terncode.feature.composer.sync.PendingRequests
import dev.terncode.feature.inbox.model.RequestKind
import dev.terncode.feature.inbox.sync.EnvironmentRows.Wanted
import dev.terncode.feature.inbox.sync.RequestText
import dev.terncode.feature.inbox.sync.ShellRows
import dev.terncode.protocol.model.RequestStatus
import dev.terncode.sync.Cancellable
import dev.terncode.sync.SyncClock
import dev.terncode.sync.thread.ThreadState

/**
 * The texts of the requests that rows of the inbox wait with (decision 007): one thread at a time is looked at in the
 * background, only while the machine is there, and let go as soon as its request was read. Sync thread only.
 */
internal class RequestTexts(private val hub: ThreadHub, private val clock: SyncClock, private val found: (threadId: String, RequestText) -> Unit) {
    private var wanted: List<Wanted> = emptyList()

    /** Looked at and not found: not asked again until the machine is there anew. */
    private val missed = HashSet<Wanted>()
    private var isOnline = false
    private var watch: ThreadHub.Watch? = null
    private var now: Wanted? = null
    private var timer: Cancellable? = null

    /** For the evidence: how many threads were looked at. */
    var loads = 0
        private set

    fun online(on: Boolean) {
        if (on == isOnline) return
        isOnline = on
        missed.clear()
        if (on) next() else leave()
    }

    /** The rows that lack a text, the most urgent first. */
    fun want(next: List<Wanted>) {
        wanted = next
        missed.retainAll(next.toSet())
        if (now != null && now !in next) leave()
        next()
    }

    private fun next() {
        if (!isOnline || now != null || timer != null) return
        val asked = wanted.firstOrNull { it !in missed } ?: return
        // Not in the way of what the user does.
        timer = clock.after(PAUSE) {
            timer = null
            if (isOnline && now == null && asked in wanted) look(asked) else next()
        }
    }

    private fun look(asked: Wanted) {
        now = asked
        loads++
        timer = clock.after(LIMIT) {
            timer = null
            over(asked, true)
        }
        // It can be told at once, before the handle is there.
        var answer: RequestText? = null
        val opened = hub.watch(asked.threadId) { state, _ ->
            if (now == asked) {
                val text = textOf(state, asked)
                if (watch == null) answer = text ?: answer else if (text != null) told(asked, text)
            }
        }
        if (now != asked) return opened.close()
        watch = opened
        answer?.let { told(asked, it) }
    }

    private fun told(asked: Wanted, text: RequestText) {
        wanted = wanted - asked
        over(asked, false)
        found(asked.threadId, text)
    }

    private fun over(asked: Wanted, isMissed: Boolean) {
        if (now != asked) return
        if (isMissed) missed += asked
        leave()
        next()
    }

    private fun leave() {
        timer?.cancel()
        timer = null
        now = null
        watch?.close()
        watch = null
    }

    companion object {
        /** At most so many rows of a machine have texts; the rest show Review until they are opened. */
        const val MOST = 8
        private const val PAUSE = 150L
        /** A thread that comes back from memory is called live before it has heard of the request, so only time tells. */
        private const val LIMIT = 10_000L

        fun textOf(state: ThreadState, asked: Wanted): RequestText? {
            val data = state.data ?: return null
            val record = data.records.requests.lastOrNull { it.id == asked.requestId && it.status == RequestStatus.Pending } ?: return null
            val kind = ShellRows.kindOf(record.kind) ?: return null
            val request = PendingRequests.of(listOf(record), data.items).firstOrNull() ?: return null
            return RequestText(asked.requestId, kind, wordsOf(request, kind))
        }

        /** A command that cannot be allowed with one tap has no text in a row, so that the row says Review. */
        private fun wordsOf(request: PendingRequest, kind: RequestKind): String = when (request) {
            is QuestionsRequest -> request.questions.first().text
            is ApprovalRequest -> {
                // With full access an approval is out of the ordinary: the reason is read before it is allowed.
                val isPlain = request.offer.live && request.offer.override == null && offersAllow(request) && request.offer.options.orEmpty().none { it.warning != null }
                if (kind != RequestKind.Command || isPlain) request.text else ""
            }
        }
    }
}
