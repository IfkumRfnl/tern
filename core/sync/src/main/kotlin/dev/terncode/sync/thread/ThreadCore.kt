// Ported from T3 Code packages/client-runtime/src/state/threads.ts at 58a4e59 (MIT, see NOTICE).
package dev.terncode.sync.thread

import dev.terncode.protocol.model.Entity
import dev.terncode.protocol.model.EventPayload
import dev.terncode.protocol.model.ItemStatus
import dev.terncode.protocol.model.RunStatus
import dev.terncode.protocol.model.TurnItem
import dev.terncode.sync.list.Chunked

/** More values than a server replays were held back and the stream did not catch up. */
internal class TooMuchHeld : RuntimeException("too many values before the stream caught up")

/**
 * The state of one thread and what stream values do to it. Nothing here waits or sends. Between two calls [state] is a
 * commit: the state after some value, with [cursor] naming it.
 */
internal class ThreadCore(initial: ThreadState, private val listener: ThreadListener) {
    val reducer = ThreadReducer().also { it.install(initial.data) }

    var state: ThreadState = initial
        private set
    private var told: ThreadState = initial

    /** The sequence of the last value that was looked at. */
    private var lastSequence: Long = initial.sequence

    /** The sequence the state is known to contain: what a new subscription resumes after. */
    var cursor: Long = initial.sequence
        private set

    var awaitingCompletion = false

    /** The stream of this attempt said that it is caught up. */
    var isCaughtUp = false
        private set

    /** A snapshot arrived, so there is nothing to distrust any more. */
    var snapshotArrived: () -> Unit = {}

    /** The state is complete and at rest enough to be kept. */
    var persistable: () -> Unit = {}

    var deleted: () -> Unit = {}

    /** Events and values of types this client does not know. */
    var unknown = 0
        private set

    /** How many snapshots there were. */
    var installs = 0
        private set

    /** What changed since it was last taken to be saved. */
    val unsaved = ChangeLog()
    private val held = ArrayList<ThreadInput>()
    private var heldChars = 0L
    private var isDirty = false

    fun startAttempt() {
        letGo()
        isCaughtUp = false
    }

    /** Values of the present attempt. Until it has caught up they are held, then they apply as one change, or not at all. */
    fun receive(values: List<ThreadInput>) {
        val completes = !awaitingCompletion || ThreadInput.Synchronized in values
        if (!completes || held.isNotEmpty()) {
            heldChars += values.sumOf { it.chars.toLong() }
            if (held.size + values.size > MOST_HELD || heldChars > MOST_CHARS) throw TooMuchHeld()
            held += values
            if (held.isEmpty()) return
        }
        if (!completes) {
            // A warm resume keeps its "live" status until it learns it is behind.
            if (state.status == ThreadStatus.Live) update(state.copy(status = ThreadStatus.Synchronizing))
            return publish()
        }
        if (held.isEmpty()) return applyAll(values)
        val items = ArrayList(held)
        letGo()
        applyAll(items)
    }

    private fun letGo() {
        held.clear()
        heldChars = 0
    }

    private fun applyAll(values: List<ThreadInput>) {
        val before = state
        val sequence = lastSequence
        val awaited = awaitingCompletion
        try {
            for (value in values) applyValue(value)
        } catch (e: RuntimeException) {
            if (state.status != ThreadStatus.Deleted) rollBack(before, sequence)
            awaitingCompletion = awaited
            throw e
        }
        commit()
    }

    /** What an event left half done was never shown, and the cursor must not pass it. */
    private fun rollBack(to: ThreadState, sequence: Long) {
        reducer.restore(to.data)
        state = to
        lastSequence = sequence
        isDirty = false
    }

    /** The state is whole: remember how far it reaches, show it and keep it. */
    fun commit() {
        cursor = lastSequence
        publish()
        if (!isDirty) return
        isDirty = false
        if (isAtRest()) persistable()
    }

    private fun applyValue(value: ThreadInput) {
        when (value) {
            is ThreadInput.Event -> applyEvent(value)
            is ThreadInput.Snapshot -> {
                snapshotArrived()
                install(value)
            }
            ThreadInput.Synchronized -> {
                awaitingCompletion = false
                isCaughtUp = true
                if (state.data != null && state.status != ThreadStatus.Deleted && state.error == null) update(state.copy(status = ThreadStatus.Live))
            }
            is ThreadInput.Unknown -> unknown++
        }
    }

    private fun applyEvent(value: ThreadInput.Event) {
        val event = value.event
        if (event.sequence <= lastSequence) return
        lastSequence = event.sequence
        if (event.payload == EventPayload.Other) {
            unknown++
            return
        }
        if (state.status == ThreadStatus.Deleted) return
        if (event.type == "thread.deleted") return setDeleted()
        if (state.data == null) return
        // Incomplete windows only. `expanded` stays true after the last page and says nothing about this.
        val window = state.history.window()
        if (!reducer.apply(event, window)) return
        val ordinal = (event.payload as? EventPayload.OfItem)?.item?.ordinal
        val watermark = state.history.latestLocalTurnOrdinal
        val history = if (window != null && ordinal != null && (watermark == null || ordinal > watermark)) state.history.copy(latestLocalTurnOrdinal = ordinal) else state.history
        update(ThreadState(reducer.data, if (awaitingCompletion) ThreadStatus.Synchronizing else ThreadStatus.Live, null, history, lastSequence))
        isDirty = true
    }

    fun install(snapshot: ThreadInput.Snapshot) {
        installs++
        lastSequence = snapshot.sequence
        reducer.install(snapshot.data)
        show(snapshot.history ?: ThreadHistory.EMPTY)
    }

    private fun show(history: ThreadHistory) {
        val status = when {
            state.error != null -> ThreadStatus.Cached
            awaitingCompletion -> ThreadStatus.Synchronizing
            else -> ThreadStatus.Live
        }
        update(ThreadState(reducer.data, status, state.error, history, lastSequence))
        isDirty = true
    }

    /**
     * An active thread changes many times a second and may carry large output: it is kept once its run settles. A timeline
     * the user extended can be large and is not kept at all.
     */
    fun isAtRest(): Boolean {
        val data = state.data ?: return false
        return !state.history.expanded && isIdle(data)
    }

    private var lookedAt: Chunked<Entity>? = null
    private var wasIdle = false

    /** Runs are few and change seldom, but every streamed value asks. */
    private fun isIdle(data: ThreadData): Boolean {
        val runs = data.records[RecordKind.Run]
        if (runs !== lookedAt) {
            wasIdle = data.records.runs.none { it.status in ACTIVE }
            lookedAt = runs
        }
        return wasIdle
    }

    fun setDeleted() {
        awaitingCompletion = false
        reducer.install(null)
        update(ThreadState(null, ThreadStatus.Deleted, null, ThreadHistory.EMPTY, lastSequence))
        commit()
        deleted()
    }

    /** Another version of the data that did not come from the stream. */
    fun replaceData(data: ThreadData, history: ThreadHistory = state.history, status: ThreadStatus = state.status) {
        reducer.replace(data)
        update(state.copy(data = data, history = history, status = status))
    }

    /** Items the server says are over although nothing told us. Events that arrived meanwhile win. */
    fun settle(items: Map<String, TurnItem>) {
        val data = state.data ?: return
        val settled = settled(data, items)
        if (settled === data) return
        reducer.replace(settled)
        show(state.history)
        commit()
    }

    fun setHistory(history: ThreadHistory) = update(state.copy(history = history))

    fun setStatus(status: ThreadStatus, error: String? = state.error) = update(state.copy(status = status, error = error))

    private fun update(next: ThreadState) {
        if (!next.isSameAs(state)) state = next
    }

    fun publish() {
        if (state === told) return
        told = state
        val change = reducer.takeChanges()
        unsaved.add(change)
        listener.changed(state, change)
    }

    companion object {
        /** T3 replays 128 events at most, then it sends a snapshot and what came meanwhile. */
        const val MOST_HELD = 8_192

        /** Of their texts as they came. A window is 1 MiB. */
        const val MOST_CHARS = 16L * 1024 * 1024
        private val ACTIVE = setOf(RunStatus.Preparing, RunStatus.Starting, RunStatus.Running)

        /** Only local copies that are still active take the server's item. */
        fun settled(data: ThreadData, items: Map<String, TurnItem>): ThreadData {
            var list = data.items
            for (at in list.indices) server(items, list[at].id, list[at].status)?.let { list = list.with(at, it) }
            var rows = data.rows
            for (at in rows.indices) {
                val row = rows[at]
                if (row.sourceThreadId == data.thread.id) server(items, row.sourceItemId, row.item.status)?.let { rows = rows.with(at, row.with(it)) }
            }
            return if (list === data.items && rows === data.rows) data else data.withTimeline(list, rows)
        }

        private fun server(items: Map<String, TurnItem>, id: String, status: ItemStatus): TurnItem? = if (isWorkActive(status)) items[id] else null
    }
}
