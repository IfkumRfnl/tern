// Ported from T3 Code packages/client-runtime/src/state/captain.ts (captainRequestsAtom, captainRequestText) at b8e36dc67
// (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.calls.flag
import dev.terncode.calls.items
import dev.terncode.calls.words
import dev.terncode.design.components.AskedChoice
import dev.terncode.feature.cards.AskedAnswer
import dev.terncode.feature.cards.AskedQuestion
import dev.terncode.feature.cards.CaptainAsk
import dev.terncode.feature.cards.CardAnswer
import dev.terncode.feature.cards.CardsSource
import dev.terncode.feature.cards.ThreadCard
import dev.terncode.feature.composer.model.ApprovalRequest
import dev.terncode.feature.composer.model.PendingRequest
import dev.terncode.feature.composer.model.QuestionsRequest
import dev.terncode.feature.composer.model.answer
import dev.terncode.feature.composer.model.approvalOptions
import dev.terncode.feature.composer.model.approvalTitle
import dev.terncode.feature.composer.sync.PendingRequests
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.inbox.sync.CaptainState
import dev.terncode.feature.inbox.sync.ThreadAt
import dev.terncode.protocol.model.AssistantMessageItem
import dev.terncode.protocol.model.Visibility
import dev.terncode.sync.thread.ThreadData
import dev.terncode.sync.thread.ThreadState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.json.add
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Everything that a captain and the threads below it need from the user, whatever machine they are on, in full: only the
 * threads that ask are opened. A request keeps its place, and a new one goes last, so that none takes the place of the card
 * somebody is answering. Lives as long as [scope].
 */
internal class CaptainAsks(private val backend: Backend, private val key: ThreadKey, scope: CoroutineScope) : CardsSource {
    private val flow = MutableStateFlow<List<CaptainAsk>>(emptyList())
    val asks: StateFlow<List<CaptainAsk>> get() = flow

    /** They are [asks]: none of them is a card of the thread itself. */
    override val cards: StateFlow<List<ThreadCard>> = MutableStateFlow(emptyList())

    private class Watch {
        var state: ThreadState = ThreadState.EMPTY
        var open: AutoCloseable? = null
        var isClosed = false
    }

    // Guarded by [lock]: the threads are of several machines, each with a thread of its own.
    private val lock = Any()
    private var asking: List<ThreadAt> = emptyList()
    private val watches = HashMap<ThreadKey, Watch>()

    /** Answered here and not yet gone from the thread: a second tap would answer it again. */
    private val answered = HashSet<String>()

    init {
        scope.launch {
            try {
                backend.inbox.captains.map { it.captains[key] }.distinctUntilChanged().collect(::take)
            } finally {
                take(null)
            }
        }
    }

    private fun take(state: CaptainState?) {
        val wanted = state?.asking.orEmpty().map { it.key } + listOfNotNull(key.takeIf { state != null })
        val (gone, new) = synchronized(lock) {
            asking = state?.asking.orEmpty()
            val gone = watches.keys.filter { it !in wanted }.map { it to watches.remove(it)!! }
            val new = wanted.filter { it !in watches }.map { it to Watch().also { w -> watches[it] = w } }
            gone to new
        }
        for ((at, w) in gone) backend.on(at.environmentId, {}) {
            w.isClosed = true
            w.open?.close()
        }
        for ((at, w) in new) backend.on(at.environmentId, {}) { machine ->
            if (!w.isClosed) w.open = machine.hub.watch(at.threadId) { s, _ ->
                synchronized(lock) { w.state = s }
                make()
            }
        }
        make()
    }

    private fun make() = synchronized(lock) {
        val before = flow.value
        val own = watches[key]?.state?.data
        // A question that its turn waits for takes the composer's place, so those of its threads wait.
        val pending = own?.let(::pending)
        val made = if (pending.orEmpty().any { it is QuestionsRequest && !it.offer.dismissible }) emptyList() else
            (if (pending == null) before.filter { it.own } else pending.filterIsInstance<QuestionsRequest>().map { ask(key, "", it, own = true) }) +
                asking.flatMap { t -> watches[t.key]?.state?.data?.let { of(t, it) } ?: before.filter { it.environmentId == t.environmentId && it.threadId == t.thread.id } }
        answered.retainAll(made.mapTo(HashSet()) { it.id })
        val now = made.filter { it.id !in answered }.associateBy { it.id }
        val kept = before.mapNotNull { now[it.id] }
        flow.value = kept + now.values.filter { it !in kept }
    }

    private fun pending(data: ThreadData) = PendingRequests.of(data.records.requests, data.items)

    private fun of(t: ThreadAt, data: ThreadData): List<CaptainAsk> {
        val title = t.thread.title.ifEmpty { "Untitled thread" }
        val cards = AskCards(backend, t.key)
        val only = if (t.thread.pendingRuntimeRequest?.userOnly != true) emptyList() else (maxOf(0, data.rows.size - LOOKED_AT) until data.rows.size)
            .map { data.rows[it] }.filter { it.visibility == Visibility.Local }.mapNotNull { cards.cardOf(it.item) }.map { CaptainAsk(idOf(t.key, it.id), t.environmentId, t.thread.id, title, it) }
        val all = pending(data).map { ask(t.key, title, it) } + only
        if (all.isNotEmpty()) return all
        val wait = t.thread.pendingBackgroundTasks?.let { runCatching { it.parse() }.getOrNull() }.items.firstOrNull { it.flag("needsUserAction") } ?: return emptyList()
        // The agent's last words say what it waits for.
        val said = (data.items.lastOrNull { it is AssistantMessageItem } as AssistantMessageItem?)?.text?.trim().orEmpty()
        return listOf(CaptainAsk(idOf(t.key, "action"), t.environmentId, t.thread.id, title, null, said.ifEmpty { wait.words("description") }.ifEmpty { "It waits for something you do outside T3 Code. Open the thread for details." }))
    }

    private fun idOf(at: ThreadKey, request: String) = "asks:${at.environmentId}:${at.threadId}:$request"

    private fun ask(at: ThreadKey, title: String, r: PendingRequest, own: Boolean = false): CaptainAsk {
        val id = idOf(at, r.id)
        val card = when (r) {
            is ApprovalRequest -> ThreadCard.ChildApproval(
                id, at.threadId, r.id, title, approvalTitle(r), r.why, r.text, if (r.offer.live) approvalOptions(r).map { AskedChoice(it.decision.wire, it.label) } else emptyList(),
                approvalOptions(r).firstNotNullOfOrNull { it.warning },
            )
            is QuestionsRequest -> ThreadCard.ChildQuestion(id, at.threadId, r.id, title, r.questions.map { q ->
                AskedQuestion(q.id, q.text, q.about, q.choices.map { AskedAnswer(it.answer, it.label, it.about) }, q.rules.multi, q.rules.minSelections ?: 1, q.rules.allowsOther, q.rules.required != false)
            }, r.offer.live)
        }
        return CaptainAsk(id, at.environmentId, at.threadId, title, card, own = own, dismissible = r is QuestionsRequest && r.offer.dismissible)
    }

    /** Null when the machine took it. */
    override suspend fun answer(card: ThreadCard, answer: CardAnswer): String? {
        val ask = flow.value.firstOrNull { it.card?.id == card.id } ?: return null
        val calls = backend.calls(ask.environmentId)
        suspend fun respond(body: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) = calls.order("runtime-request.respond", ask.threadId, body)
        val no = when (card) {
            is ThreadCard.ChildApproval -> {
                val given = answer as? CardAnswer.Decide ?: return null
                respond {
                    put("requestId", card.requestId)
                    put("decision", given.decision)
                }
            }
            is ThreadCard.ChildQuestion -> if (answer == CardAnswer.Decline) calls.order("thread.user-input.dismiss", ask.threadId) { put("requestId", card.requestId) } else {
                val given = answer as? CardAnswer.Answers ?: return null
                respond {
                    put("requestId", card.requestId)
                    putJsonObject("answers") {
                        given.one.forEach { (id, words) -> put(id, words) }
                        given.many.forEach { (id, all) -> putJsonArray(id) { all.forEach { add(it) } } }
                    }
                }
            }
            else -> AskCards(backend, ThreadKey(ask.environmentId, ask.threadId)).answer(card, answer)
        }
        if (no == null) {
            synchronized(lock) { answered += ask.id }
            make()
        }
        return no
    }

    private companion object {
        const val LOOKED_AT = 200
    }
}
