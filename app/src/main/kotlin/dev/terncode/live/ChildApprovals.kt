// Ported from T3 Code packages/client-runtime/src/state/threadRequests.ts (createChildThreadApprovalsAtom) and
// apps/mobile/src/features/threads/ChildThreadApprovals.tsx (ChildApproval: respondToApproval on the child) at 2fe9f932
// (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.feature.cards.CardAnswer
import dev.terncode.feature.cards.ThreadCard
import dev.terncode.feature.composer.model.ApprovalRequest
import dev.terncode.feature.composer.model.approvalTitle
import dev.terncode.feature.composer.model.hasNoWords
import dev.terncode.feature.composer.model.offersAllow
import dev.terncode.feature.composer.model.offersDeny
import dev.terncode.feature.composer.model.showsItself
import dev.terncode.feature.composer.sync.PendingRequests
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.thread.model.AskingChild
import dev.terncode.feature.thread.model.ChildInputs
import dev.terncode.sync.shell.ShellChange
import dev.terncode.sync.shell.ShellState
import dev.terncode.sync.thread.ThreadState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.serialization.json.put

/**
 * The approvals that threads below this one wait for, as cards that answer them here. Only a child that asks for approval
 * is opened, as T3 subscribes only to those. Lives as long as [scope]; [changed] is told on the sync thread.
 */
internal class ChildApprovals(private val backend: Backend, private val key: ThreadKey, scope: CoroutineScope, private val changed: () -> Unit) {
    @Volatile
    var cards: List<ThreadCard> = emptyList()
        private set

    // Of the sync thread.
    private var asking: List<AskingChild> = emptyList()
    private val watches = HashMap<String, AutoCloseable>()
    private val states = HashMap<String, ThreadState>()
    private var shell: AutoCloseable? = null
    private var isOver = false

    /** Decided here and not yet gone from the child: a second tap would answer it again. */
    private val decided = HashSet<String>()

    private val watcher = object : MachineWatcher {
        override fun shell(machine: Machine, state: ShellState, change: ShellChange) = read(machine)
    }

    init {
        backend.on(key.environmentId, {}) { machine ->
            if (isOver) return@on
            shell = machine.watch(watcher)
            read(machine)
        }
        scope.launch {
            try {
                awaitCancellation()
            } finally {
                close()
            }
        }
    }

    private fun read(machine: Machine) {
        val threads = machine.shell.data?.threads.orEmpty()
        val next = ChildInputs.of(threads, key.threadId).filter { it.approval }
        val ids = next.mapTo(HashSet()) { it.threadId }
        for (id in watches.keys.filter { it !in ids }) {
            watches.remove(id)?.close()
            states.remove(id)
        }
        for (child in next) if (child.threadId !in watches) {
            watches[child.threadId] = machine.hub.watch(child.threadId) { state, _ ->
                states[child.threadId] = state
                make()
            }
        }
        if (next == asking) return
        asking = next
        make()
    }

    private fun make() {
        val made = asking.flatMap { child ->
            val data = states[child.threadId]?.data ?: return@flatMap emptyList()
            PendingRequests.of(data.records.requests, data.items).filterIsInstance<ApprovalRequest>().map { cardOf(child, it) }
        }
        decided.retainAll(made.mapTo(HashSet()) { it.id })
        val shown = made.filter { it.id !in decided }
        if (shown == cards) return
        cards = shown
        changed()
    }

    /** Allow only where the card shows all that is allowed; else the child's own card decides it. */
    private fun cardOf(child: AskingChild, r: ApprovalRequest) = ThreadCard.ChildApproval(
        "child:${child.threadId}:${r.id}", child.threadId, r.id, child.title.ifEmpty { "Untitled thread" }, approvalTitle(r), r.why, r.text,
        allow = offersAllow(r) && !hasNoWords(r) && showsItself(r), deny = offersDeny(r),
    )

    /** `runtime-request.respond` on the child's thread; null when the machine took it. */
    suspend fun answer(card: ThreadCard, answer: CardAnswer.Decide): String? {
        val c = card as? ThreadCard.ChildApproval ?: return null
        if (answer.accept && !c.allow) return "Open the thread to review it"
        val no = backend.calls(key.environmentId).order("runtime-request.respond", c.threadId) {
            put("requestId", c.requestId)
            put("decision", if (answer.accept) "accept" else "decline")
        }
        if (no == null) backend.on(key.environmentId, {}) {
            decided += c.id
            make()
        }
        return no
    }

    private fun close() = backend.on(key.environmentId, {}) {
        isOver = true
        shell?.close()
        watches.values.forEach(AutoCloseable::close)
        watches.clear()
        states.clear()
    }
}
