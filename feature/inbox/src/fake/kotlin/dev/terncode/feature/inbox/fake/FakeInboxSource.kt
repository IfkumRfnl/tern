package dev.terncode.feature.inbox.fake

import dev.terncode.feature.inbox.model.AnswerPhase
import dev.terncode.feature.inbox.model.Bucket
import dev.terncode.feature.inbox.model.InboxAction
import dev.terncode.feature.inbox.model.InboxRow
import dev.terncode.feature.inbox.model.InboxSource
import dev.terncode.feature.inbox.model.InboxState
import dev.terncode.feature.inbox.model.LineKind
import dev.terncode.feature.inbox.model.LinkStatus
import dev.terncode.feature.inbox.model.MachineLink
import dev.terncode.feature.inbox.model.MessageHit
import dev.terncode.feature.inbox.model.MessageHits
import dev.terncode.feature.inbox.model.RowAnswer
import dev.terncode.feature.inbox.model.RowLine
import dev.terncode.feature.inbox.model.RowPlace
import dev.terncode.feature.inbox.model.RowRequest
import dev.terncode.feature.inbox.model.RowTime
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.inbox.model.UndoStep
import dev.terncode.feature.inbox.model.UsageChip
import dev.terncode.feature.inbox.model.buildSections
import dev.terncode.feature.inbox.model.sortKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * An inbox without a server. [rows] is how many threads there are. With [live] it plays what the prototype plays: the
 * hairline after the start, a thread that finishes, working threads that change their step.
 */
class FakeInboxSource(
    private val scope: CoroutineScope,
    rows: Int = 40,
    live: Boolean = true,
    private val clock: () -> Long = System::currentTimeMillis,
) : InboxSource {
    private val data = FakeData(clock())
    private val threads = LinkedHashMap<ThreadKey, InboxRow>()
    private val undo = HashMap<ThreadKey, InboxRow>()
    private var environments = data.environments
    private var older = OLDER
    private var syncing = false
    private val flow = MutableStateFlow(InboxState())
    override val state: StateFlow<InboxState> get() = flow

    init {
        data.rows(rows).forEach { threads[it.key] = it }
        publish()
        if (live) scope.launch { play() }
    }

    override fun dispatch(action: InboxAction) {
        when (action) {
            is InboxAction.OnThread -> onThread(action)
            is InboxAction.Undo -> undo.remove(action.action.key)?.let { put(it) }
            is InboxAction.Restore -> threads[action.key]?.let { r ->
                if (action.steps.first() is UndoStep.Pin) put(r.with(place = r.place.copy(pinned = true))) else move(r, Bucket.Recent, r.time.copy(snoozedUntil = 0))
            }
            InboxAction.LoadOlderSettled -> Unit
            is InboxAction.FoldWorking, is InboxAction.Visit, is InboxAction.DiscardUnsent, is InboxAction.RegenerateTitle, is InboxAction.EditGroup -> Unit
            is InboxAction.ShowEnvironment -> {
                environments = environments.map { if (it.id == action.id) it.copy(shown = action.on) else it }
                publish()
            }
            is InboxAction.SwitchEnvironment -> {
                environments = environments.map { if (it.id == action.id) it.copy(shown = action.on || it.shown, isOn = action.on) else it }
                publish()
            }
            is InboxAction.Reconnect -> scope.launch { reconnect(action.id) }
            is InboxAction.SearchMessages -> flow.value = flow.value.with(messageHits = hits(action.query))
        }
    }

    private fun onThread(a: InboxAction.OnThread) {
        val row = threads[a.key] ?: return
        when (a) {
            is InboxAction.Allow -> answer(row, a.seen, RowAnswer(AnswerPhase.Given, true, a.tap), "Running the command")
            is InboxAction.Deny -> answer(row, a.seen, RowAnswer(AnswerPhase.Given, false, a.tap), "Looking for another way")
            is InboxAction.Settle -> move(row, Bucket.Settled, row.time.copy(workingSince = 0))
            is InboxAction.MoveToRecent -> move(row, Bucket.Recent, row.time)
            is InboxAction.Snooze -> move(row, Bucket.Snoozed, RowTime(row.time.activityAt, 0, a.until))
            is InboxAction.Pin -> put(row.with(place = row.place.copy(pinned = a.on)))
            is InboxAction.MarkUnread -> put(row.with(place = row.place.copy(unread = a.on)))
            is InboxAction.SetGroup -> put(row.withMarks(row.marks.copy(group = a.group)))
            is InboxAction.Archive, is InboxAction.Delete -> {
                undo[a.key] = row
                threads.remove(a.key)
                publish()
            }
        }
    }

    private fun answer(row: InboxRow, seen: RowRequest, answer: RowAnswer, next: String) {
        val request = row.request ?: return
        if (!request.asksAs(seen)) return put(row.withRequest(request.copy(answer = RowAnswer(AnswerPhase.NotSent, answer.allow, answer.tap))))
        put(row.withRequest(request.copy(answer = answer)))
        scope.launch {
            delay(ANSWER_MS)
            val now = threads[row.key]?.takeIf { it.request?.id == seen.id } ?: return@launch
            val time = RowTime(clock(), clock())
            put(now.withRequest(null).with(RowPlace(Bucket.Working, sortKey(Bucket.Working, time)), time, RowLine(LineKind.Plain, next)))
        }
    }

    private fun move(row: InboxRow, to: Bucket, time: RowTime) {
        undo[row.key] = row
        val place = RowPlace(to, sortKey(to, time), row.place.pinned && to == Bucket.Recent)
        val line = if (row.line.kind == LineKind.Plain || row.line.kind == LineKind.Failed) row.line else RowLine(LineKind.Plain, "Put away")
        put(row.withRequest(if (to == Bucket.Snoozed) row.request else null).with(place, time, line))
    }

    private fun put(row: InboxRow) {
        threads[row.key] = row
        publish()
    }

    private suspend fun reconnect(id: String) {
        fun link(l: MachineLink) {
            environments = environments.map { if (it.id == id) it.copy(link = l) else it }
            publish()
        }
        link(MachineLink(LinkStatus.Connecting))
        delay(1500)
        link(MachineLink(LinkStatus.Online, "Tunnel", 118))
        syncing = true
        publish()
        delay(1400)
        syncing = false
        publish()
    }

    /** As if the server had found the word in a message of the last thread. */
    private fun hits(query: String): MessageHits =
        MessageHits(query, if (query.length > 2) listOfNotNull(threads.values.lastOrNull()?.key?.let { MessageHit(it) }) else emptyList())

    private fun publish() {
        val hidden = environments.filter { !it.shown }.mapTo(HashSet()) { it.id }
        flow.value = InboxState(
            environments,
            listOf(UsageChip("5h", 62, "Claude 5 hour limit", "claudeAgent"), UsageChip("wk", 18, "Codex weekly limit", "codex")),
            buildSections(threads.values, hidden, older),
            data.projects,
            messageHits = flow.value.messageHits,
            syncingThreads = syncing,
        )
    }

    private suspend fun play() {
        delay(500)
        syncing = true
        publish()
        delay(1900)
        syncing = false
        threads.values.firstOrNull { it.key.threadId == "gloss" }?.let { finish(it) }
        publish()
        var step = 0
        while (true) {
            delay(STEP_MS)
            val working = threads.values.filter { it.working }
            if (working.isNotEmpty()) {
                val row = working[step % working.size]
                put(row.with(line = STEPS[step % STEPS.size]))
                step++
            }
        }
    }

    private fun finish(row: InboxRow) {
        val time = RowTime(clock() - 40_000)
        threads[row.key] = row.with(RowPlace(Bucket.Recent, time.activityAt, unread = true), time, RowLine(LineKind.Plain, "Done. 22 links added"))
    }

    private companion object {
        const val OLDER = 22
        const val ANSWER_MS = 650L
        const val STEP_MS = 2500L
        val STEPS = listOf(
            RowLine(LineKind.Plain, "Editing QueueStore.kt"),
            RowLine(LineKind.Code, "cargo bench --bench recover"),
            RowLine(LineKind.Plain, "Drafting three screens"),
            RowLine(LineKind.Code, "./gradlew :sync:test"),
            RowLine(LineKind.Plain, "Reading token.rs"),
            RowLine(LineKind.Plain, "Writing the reply"),
        )
    }
}
