// When a queued message can be sent at once and a thread can go on follows T3 Code packages/client-runtime/src/state
// (threadWorkflows.ts, threadExecution.ts, resumeThread.ts) at 2fe9f932, and startsOwnTurn (threadWorkflows.ts,
// apps/mobile/src/features/threads/ThreadQueueControl.tsx) at ec4afc4a9 (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.feature.composer.sync.Selections
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.thread.view.Queued
import dev.terncode.feature.thread.view.ResumeMark
import dev.terncode.protocol.model.RequestStatus
import dev.terncode.protocol.model.Run
import dev.terncode.protocol.model.RunStatus
import dev.terncode.sync.thread.ThreadData
import dev.terncode.sync.thread.ThreadState
import dev.terncode.sync.thread.ThreadStatus
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** Sending a waiting message now, and having a thread go on that was stopped. Asked for at once or not at all. */
internal class QueueOrders(private val backend: Backend, private val key: ThreadKey, private val scope: CoroutineScope, private val latest: () -> ThreadState, private val changed: () -> Unit) {
    private val lock = Any()
    private val sending = HashSet<String>()
    private val moving = HashSet<String>()
    private var isResuming = false

    /** What is said of waiting messages that are on their way. */
    fun marks(): Map<String, String> = synchronized(lock) { sending.associateWith { "Sending…" } + moving.associateWith { "Moving…" } }

    private val steering = Steering()

    /** Asked with every event of the thread: nothing is looked at that need not be. */
    fun canSend(): Boolean {
        val data = latest().takeIf { it.status == ThreadStatus.Live }?.data ?: return false
        return data.records.runs.any { it.status == RunStatus.Queued } && steering.canSendQueued(data)
    }

    /**
     * Waiting messages that may not be sent now: while a run is on, one that needs its own turn is not steered into it,
     * unless that run only compacts. Asked with every event of the thread, so it is empty at once where nothing needs it.
     */
    fun ownTurn(): Set<String> {
        val data = latest().takeIf { it.status == ThreadStatus.Live }?.data ?: return emptySet()
        val runs = data.records.runs
        if (runs.none { it.status == RunStatus.Queued && startsOwnTurn(it) } || activeRun(runs) == null || steering.promoteSkipsCompaction(data)) return emptySet()
        return runs.mapNotNullTo(HashSet()) { run -> run.userMessageId.takeIf { run.status == RunStatus.Queued && startsOwnTurn(run) } }
    }

    /** Main thread. */
    fun send(message: Queued) {
        val data = latest().data ?: return
        val run = data.records.runs.lastOrNull { it.userMessageId == message.id && it.status == RunStatus.Queued } ?: return backend.notice("That message has started")
        val active = activeRun(data.records.runs)
        // T3 offers no Send now here; the message goes when the run ends.
        if (active != null && startsOwnTurn(run) && !steering.promoteSkipsCompaction(data)) return
        if (!synchronized(lock) { sending.add(message.id) }) return
        changed()
        scope.launch {
            val calls = backend.calls(key.environmentId)
            val trouble = if (active == null) calls.order("queued-run.start", key.threadId) { put("runId", run.id) }
            else calls.order("queued-message.promote-to-steer", key.threadId) {
                put("queuedRunId", run.id)
                put("targetRunId", active.id)
            }
            synchronized(lock) { sending -= message.id }
            changed()
            trouble?.let(backend::notice)
        }
    }

    /** One place up or down. Main thread. */
    fun move(message: Queued, up: Boolean) {
        val data = latest().data ?: return
        val to = QueueMoves.target(data.records.runs, data.records.messages, message.id, up) ?: return
        // One at a time: a second order would be about a queue that no longer stands so.
        if (!synchronized(lock) { moving.isEmpty() && sending.isEmpty() && moving.add(message.id) }) return
        changed()
        scope.launch {
            val trouble = backend.calls(key.environmentId).order("queued-run.reorder", key.threadId) {
                put("runId", to.runId)
                put("beforeRunId", to.beforeRunId)
            }
            synchronized(lock) { moving -= message.id }
            changed()
            trouble?.let(backend::notice)
        }
    }

    /** A fresh session or a requested result needs its own turn: it may skip compaction, not steer (T3's startsOwnTurn). */
    private fun startsOwnTurn(run: Run) = run.freshContext || run.outputSchema != null

    private fun resumable(data: ThreadData): Run? {
        val run = data.records.runs.filter { it.status != RunStatus.Queued && !(it.status == RunStatus.Cancelled && it.startedAt == null) }.maxByOrNull { it.ordinal } ?: return null
        val isLimited = run.status == RunStatus.Failed && backend.machine(key.environmentId)?.shell?.data?.threads?.firstOrNull { it.id == key.threadId }.let { it?.latestRunId == run.id && it.lastErrorClass == "usage_limit" }
        if (run.status != RunStatus.Interrupted && !isLimited) return null
        return run.takeIf { Continuation.canContinue(data, it) }
    }

    private fun isHeld(data: ThreadData) = data.records.runs.any { it.status == RunStatus.Queued && it.queueHeld }

    /** Null while something runs, and where there is nothing to go on with. */
    fun resume(): ResumeMark? {
        val state = latest()
        val data = state.data ?: return null
        if (state.status != ThreadStatus.Live || activeRun(data.records.runs) != null) return null
        val run = resumable(data)
        val held = isHeld(data)
        if (run == null && !held || run != null && data.records.requests.any { it.status == RequestStatus.Pending }) return null
        val words = if (run == null) "The queue is paused" else if (run.status == RunStatus.Failed) "Stopped by a limit" else "Stopped"
        return ResumeMark(words, if (run == null) "Resume" else "Continue", synchronized(lock) { isResuming }, run?.id?.takeIf { run.status == RunStatus.Failed }, isQueue = run == null)
    }

    /** The run that was stopped goes on; else the queue does. A queue that is held behind it is let go of with it. */
    fun goOn() {
        val data = latest().data ?: return
        val run = resumable(data)
        val held = isHeld(data)
        val model = backend.keep[key].model
        if (synchronized(lock) { isResuming.also { isResuming = true } }) return
        changed()
        scope.launch {
            val calls = backend.calls(key.environmentId)
            var trouble: String? = null
            if (run != null) trouble = calls.order("message.dispatch", key.threadId) {
                put("createdBy", "user")
                put("creationSource", "mobile")
                put("messageId", "message-${UUID.randomUUID()}")
                put("manualContinuationOfRunId", run.id)
                // T3 sends no words of its own; the client puts the server's fallback in (operations/commands.ts startThreadTurn).
                put("text", Continuation.FALLBACK_TEXT)
                putJsonArray("attachments") { }
                // The model picked since the run stopped, as T3's resumeThread sends the composer's selection.
                model?.let { put("modelSelection", Selections.json(it)) }
                putJsonObject("dispatchMode") { put("type", "start_immediately") }
            }
            if (trouble == null && held) trouble = calls.order("queue.resume", key.threadId)
            synchronized(lock) { isResuming = false }
            changed()
            trouble?.let(backend::notice)
        }
    }
}
