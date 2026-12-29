package dev.terncode.live

import dev.terncode.calls.Answer
import dev.terncode.calls.at
import dev.terncode.calls.trouble
import dev.terncode.feature.composer.model.Draft
import dev.terncode.feature.composer.sync.Payloads
import dev.terncode.feature.composer.sync.SentCommands
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.thread.view.DockMarks
import dev.terncode.feature.thread.view.Queued
import dev.terncode.feature.thread.view.StopMark
import dev.terncode.protocol.model.Run
import dev.terncode.protocol.model.RunStatus
import dev.terncode.protocol.model.TurnItem
import dev.terncode.protocol.model.UserMessageItem
import dev.terncode.sync.outbox.OutboxItem
import dev.terncode.sync.outbox.OutboxStatus
import dev.terncode.sync.thread.ThreadData
import dev.terncode.sync.thread.ThreadState
import dev.terncode.sync.thread.ThreadStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Stop, and taking a message back out of the machine's queue: one of each at a time, and what is said about them is what the
 * outbox knows. [latest] is the thread as the machine last told it, [changed] makes the screen's state anew.
 */
internal class RunOrders(
    private val backend: Backend,
    private val key: ThreadKey,
    private val latest: () -> ThreadState,
    private val changed: () -> Unit,
    private val scope: CoroutineScope? = null,
) {
    private val id = key.threadId
    private val lock = Any()

    /** The user has tapped and the sync thread has not looked yet. */
    private var isStopTapped = false
    private val queueTaps = HashSet<String>()
    private var items: List<OutboxItem> = emptyList()
    private var isOnline = false

    /** Messages that the machine has let go of, by its word, though the thread may not say so yet. */
    private val returned = HashSet<String>()

    /** Words whose fate is looked at once more in a moment. Sync thread. */
    private val unsettled = HashSet<String>()

    /** The run the machine was asked to stop, since it took the order. */
    private var stopping: String? = null

    /** Runs whose Stop the user has confirmed: later taps stop at once (T3 #45111). */
    private val confirmed = HashSet<String>()

    val watcher = object : MachineWatcher {
        override fun status(machine: Machine) = look(machine)

        override fun command(machine: Machine, threadId: String, commandId: String) {
            if (threadId != id) return
            look(machine)
            resolveLeft(machine)
        }
    }

    /** Told of a run that goes on although the machine was asked to stop it. Sync thread. */
    var notHeeded: (String) -> Unit = {}

    /** Sync thread. */
    fun look(machine: Machine) {
        val now = SentCommands.read(machine.commands(id)).filter { SentCommands.head(it)?.type in ORDERS }
        synchronized(lock) {
            items = now
            isOnline = machine.isOnline
        }
        changed()
    }

    private val name: String get() = backend.inbox.environment(key.environmentId)?.name ?: "the machine"

    // What is said

    fun marks(): DockMarks {
        val state = latest()
        val runs = state.data?.records?.runs.orEmpty()
        val active = activeRun(runs)
        val title = state.data?.thread?.title?.ifBlank { null } ?: backend.inbox.row(key)?.title?.ifBlank { null } ?: "this thread"
        return synchronized(lock) {
            DockMarks(stopMark(active?.id), stopAsks = active?.id?.takeIf { it !in confirmed }?.let { title }, queue = runs.filter { it.status == RunStatus.Queued }.mapNotNull { run -> queueMark(run)?.let { checkNotNull(run.userMessageId) to it } }.toMap())
        }
    }

    private fun orderOf(type: String, runId: String?) = items.lastOrNull { i -> SentCommands.head(i).let { it?.type == type && it.runId == runId } }

    private fun stopMark(run: String?): StopMark? {
        val order = orderOf(STOP, run)?.let { wordsOf(it, "Stopping…") }
        return when {
            run == null -> null
            order != null -> StopMark(order)
            isStopTapped || stopping == run -> StopMark("Stopping…")
            else -> null
        }
    }

    private fun queueMark(run: Run): String? {
        val message = run.userMessageId ?: return null
        val doing = if (backend.words[message]?.from == WordsFrom.Queue) "Taking back…" else "Removing…"
        // A receipt can arrive before the thread removes the queued run.
        return orderOf(CANCEL, run.id)?.let { wordsOf(it, doing) } ?: if (message in queueTaps || message in returned) doing else null
    }

    /** Null for one that has ended and stands no more. */
    private fun wordsOf(item: OutboxItem, doing: String): String? = when (item.status) {
        OutboxStatus.Queued -> if (isOnline) doing else "Waiting for $name"
        OutboxStatus.InFlight, OutboxStatus.Acked, OutboxStatus.Confirmed -> doing
        OutboxStatus.Unknown, OutboxStatus.Unreadable -> "Not confirmed"
        OutboxStatus.Rejected -> if (item.canDiscard) null else "Not confirmed"
        OutboxStatus.NotSent, OutboxStatus.NotDelivered, OutboxStatus.AnsweredElsewhere -> null
    }

    // Stop

    /** Main thread. In the state when it returns. */
    fun stop() {
        synchronized(lock) {
            if (isStopTapped) return
            isStopTapped = true
        }
        changed()
        // What the user sees, and not what may have started meanwhile.
        val seenRun = activeRun(latest().data?.records?.runs.orEmpty())
        val seen = seenRun?.id
        seen?.let { synchronized(lock) { confirmed += it } }
        // T3: Stop while the worktree is being set up cancels the setup; only a setup that was no longer running goes on to the run.
        if (seenRun != null && seenRun.status == RunStatus.Preparing && scope != null) return cancelSetupFirst(seenRun.id)
        interrupt(seen)
    }

    private fun cancelSetupFirst(seen: String) {
        checkNotNull(scope).launch {
            val calls = backend.calls(key.environmentId)
            val answer = calls.ask("worktreeSetup.cancel", buildJsonObject { put("threadId", id) })
            val cancelled = (answer as? Answer.Given)?.value.at("cancelled").let { (it as? JsonPrimitive)?.booleanOrNull }
            if (answer is Answer.Given && cancelled == false) interrupt(seen) else stopped(null, answer.trouble(calls.name))
        }
    }

    private fun interrupt(run: String?) {
        backend.on(key.environmentId, { stopped(null, "Stop was not sent: the machine is not there") }) { machine ->
            val now = activeRun(latest().data?.records?.runs.orEmpty())?.id
            look(machine)
            val stands = synchronized(lock) { orderOf(STOP, run)?.let { wordsOf(it, "") } != null || stopping == run }
            when {
                run == null -> stopped(null, "Nothing is running")
                now != run -> stopped(null, "That run is over")
                stands -> stopped(null, null)
                else -> ask(machine, run)
            }
        }
    }

    private fun ask(machine: Machine, run: String) {
        val command = try {
            machine.submit(Payloads.interrupt(id, run))
        } catch (_: Exception) {
            return stopped(null, "Stop could not be saved. Try again")
        }
        stopped(machine, null)
        machine.whenGone(command) { accepted ->
            if (!accepted) return@whenGone
            synchronized(lock) { stopping = run }
            // Work that still looks active is asked for one by one, as T3's client does.
            machine.post { machine.hub.session(id)?.reconcilePendingWork() }
            // An agent that does not heed it can be asked again.
            machine.sync.after(AGAIN) {
                synchronized(lock) { if (stopping == run) stopping = null }
                changed()
                if (activeRun(latest().data?.records?.runs.orEmpty())?.id == run) notHeeded(run)
            }
        }
    }

    private fun stopped(machine: Machine?, words: String?) {
        synchronized(lock) { isStopTapped = false }
        if (machine != null) look(machine) else changed()
        words?.let(backend::notice)
    }

    // The queue

    /** Main thread. [keeps]: the words come back into the field, once the machine has let go of the message, and not if that is uncertain. */
    /** New words for a queued message: it keeps its place. Only while it still waits. */
    fun revise(message: Queued, text: String, kept: List<String>? = null) {
        val new = QueuedEdit.take(backend, key, message.id)
        // The words were typed and are not lost: they go to the message field.
        fun back(why: String) {
            backend.notice("$why. Your edit is in the message field")
            QueuedEdit.back(backend, key, text, new)
        }
        backend.on(key.environmentId, { backend.drafts.afterwards { back("The machine is not there") } }) { machine ->
            val records = latest().data?.records
            val run = records?.runs?.lastOrNull { it.userMessageId == message.id }
            when {
                !machine.isOnline -> back("Not now: $name is not there")
                synchronized(lock) { message.id in returned } -> back("That message was removed")
                run == null || run.status != RunStatus.Queued -> back("That message has started")
                synchronized(lock) { queueMark(run) != null } -> back("That message is being removed")
                else -> try {
                    // T3 queued-run.edit: the files sent replace all of them, so those that stay go again as they were.
                    val files = kept?.let { ids -> records.messages.firstOrNull { it.id == message.id }?.attachments.orEmpty().filter { it.id in ids }.map(QueuedFiles::json) + new.files.map(Payloads::attachment) }
                    machine.submit(Payloads.reviseQueued(key.threadId, run.id, text, files))
                    // The machine has them, and nothing here needs them any more.
                    backend.attachments.dropped(new.holder, key.environmentId)
                } catch (_: Exception) {
                    back("That could not be saved")
                }
            }
        }
    }

    fun cancel(message: Queued, keeps: Boolean) {
        synchronized(lock) { if (!queueTaps.add(message.id)) return }
        changed()
        backend.on(key.environmentId, { cancelled(message, "The machine is not there") }) { machine -> cancelled(message, tryCancel(machine, message, keeps)) }
    }

    private fun cancelled(message: Queued, words: String?) {
        synchronized(lock) { queueTaps -= message.id }
        changed()
        words?.let(backend::notice)
    }

    /** What went wrong, or null. */
    private fun tryCancel(machine: Machine, message: Queued, keeps: Boolean): String? {
        look(machine)
        val state = latest()
        val records = state.data?.records
        val run = records?.runs?.lastOrNull { it.userMessageId == message.id }
        if (!machine.isOnline || state.status != ThreadStatus.Live || records == null) return "Not now: $name is not there"
        if (run == null || run.status != RunStatus.Queued) return "That message has started"
        if (synchronized(lock) { orderOf(CANCEL, run.id)?.let { wordsOf(it, "") } } != null) return null
        // All of them, not the one line of the chip.
        val words = records.messages.lastOrNull { it.id == message.id }
        // The machine has let go of it and the thread does not say so yet.
        val before = backend.words[message.id]
        if (before?.isReady == true || synchronized(lock) { message.id in returned }) return null
        if (keeps && words == null) return "Its words are not here"
        if (keeps && words?.attachments?.isNotEmpty() == true) return "It has attachments, which cannot be taken back yet"
        if (keeps && !backend.words.put(KeptWord(message.id, key, Drafts.key(key.environmentId, id), Draft(words?.text.orEmpty()), WordsFrom.Queue))) return "The words could not be saved"
        val command = try {
            machine.submit(Payloads.cancelQueued(id, run.id))
        } catch (_: Exception) {
            // An earlier order may still bring them back.
            if (keeps && before == null) backend.words.drop(message.id) else if (keeps) backend.words.leave(message.id)
            return "That could not be saved"
        }
        // The user wants it gone, also what an earlier order was to bring back.
        if (!keeps) backend.words.drop(message.id)
        machine.whenGone(command) { accepted ->
            if (accepted) synchronized(lock) { returned += message.id }
            machine.post {
                if (accepted) backend.words.ready(message.id) else backend.words.leave(message.id)
                look(machine)
                resolveLeft(machine)
            }
        }
        look(machine)
        return null
    }

    /**
     * What a process before this one was taking back, or an order that ended unconfirmed: the thread says what it can. A run that looks
     * queued says nothing, the event that ends it may still come. A cancelled one is not proof either: T3 marks a message's run
     * cancelled when it steers the message into the run that is going on, and says so an event later. Sync thread.
     */
    fun resolveLeft(machine: Machine) {
        val state = latest()
        val data = state.data
        if (state.status != ThreadStatus.Live || data == null) return
        for (word in backend.words.leftOf(key.environmentId, id)) {
            if (word.from != WordsFrom.Queue) continue
            val run = data.records.runs.lastOrNull { it.userMessageId == word.messageId }
            if (synchronized(lock) { if (run == null) items.any { SentCommands.head(it)?.type == CANCEL && wordsOf(it, "") != null } else orderOf(CANCEL, run.id) != null }) continue
            when {
                run != null && run.status == RunStatus.Queued -> unsettled -= word.messageId
                run != null && hasRun(run) -> backend.words.drop(word.messageId)
                isDelivered(data, word.messageId, run) -> backend.words.drop(word.messageId)
                unsettled.add(word.messageId) -> machine.sync.after(SETTLES) { settle(machine, word) }
            }
        }
    }

    /** Whatever would have followed is here. Nobody can say more: the user decides, and knows. */
    private fun settle(machine: Machine, word: KeptWord) {
        if (!unsettled.remove(word.messageId) || backend.words[word.messageId]?.isReady != false) return
        val state = latest()
        val data = state.data
        val run = data?.records?.runs?.lastOrNull { it.userMessageId == word.messageId }
        // Not now: the next event of the thread asks again.
        if (state.status != ThreadStatus.Live || data == null || run?.status == RunStatus.Queued) return
        if (run != null && hasRun(run) || isDelivered(data, word.messageId, run)) return backend.words.drop(word.messageId)
        backend.words.ready(word.messageId, isDoubtful = true)
        look(machine)
    }

    /** T3 rolls back cancelled runs too, and what was queued in them was never delivered. */
    private fun hasRun(run: Run) = run.startedAt != null || run.status !in setOf(RunStatus.Queued, RunStatus.Cancelled, RunStatus.RolledBack)

    /** The message belongs to another run than the one it waited with, or stands in the thread. A queued one has an item too, which is not shown. */
    private fun isDelivered(data: ThreadData, messageId: String, run: Run?): Boolean {
        val owner = data.records.messages.lastOrNull { it.id == messageId }?.runId
        val isAnothers = owner != null && if (run != null) owner != run.id else data.records.runs.any { it.id == owner }
        fun tells(item: TurnItem, queuedToo: Boolean) = item is UserMessageItem && item.messageId == messageId && (queuedToo || item.inputIntent != QUEUED)
        // Without the run the window is a new one: what is in its rows is shown.
        return isAnothers || data.items.any { tells(it, queuedToo = false) } || data.rows.any { tells(it.item, queuedToo = run == null) }
    }

    companion object {
        /** Longer than the events of one command are apart. */
        const val SETTLES = 3_000L
        private const val QUEUED = "queued_turn"
        private const val STOP = "run.interrupt"
        private const val CANCEL = "queued-run.cancel"
        private val ORDERS = setOf(STOP, CANCEL)
        private const val AGAIN = 10_000L
    }
}
