// Ported from T3 Code packages/client-runtime/src/state/shell.ts (applyLocked) at 58a4e59; `throughSequence` from the same
// function at 4b9f2a628 (#49735) (MIT, see NOTICE).
package dev.terncode.sync.shell

import dev.terncode.protocol.model.ShellSnapshot
import dev.terncode.protocol.model.ShellSnapshotItem
import dev.terncode.protocol.model.ShellSnapshotRequired
import dev.terncode.protocol.model.ShellSynchronized
import dev.terncode.protocol.model.ShellThreadRemoved
import dev.terncode.protocol.model.ShellUnknown

/** The state of the shell and what stream values do to it. Nothing is held: a value shows at once. */
internal class ShellCore(initial: ShellState, private val listener: ShellListener, private val now: () -> Long) {
    private val reducer = ShellReducer(initial.data)

    var state: ShellState = initial
        private set
    private var told = initial

    var awaitingCompletion = false

    /**
     * The subscription resumes from a cursor and has brought no snapshot of its own: the `synchronized` that ends its replay
     * may move the cursor past events the server filtered out (T3 `allowThroughSequence`).
     */
    var resumed = false

    /** The snapshot the rows descend from; null when the server did not say or refused to resume from them. */
    var origin: ShellOrigin? = null

    var unknown = 0
        private set

    /** The rows changed and come from a live server. */
    var persistable: () -> Unit = {}

    /** What may differ between the rows that were saved and these. */
    private var unsaved = ShellChange.EMPTY

    /** True when the server wants the rows to be loaded anew. */
    fun receive(values: List<ShellInput>, identity: ShellIdentity?): Boolean {
        var required = false
        for (value in values) when (val item = value.item) {
            is ShellSnapshotRequired -> required = true
            is ShellSynchronized -> if (!synchronized(item.throughSequence)) required = true
            is ShellSnapshotItem -> {
                val roots = item.resolvedRepositoryIdentityRoots
                // Once a snapshot of the socket lands, nothing may move the cursor past it.
                if (roots == null) resumed = false
                if (roots == null) install(item.snapshot, identity, if (awaitingCompletion) ShellStatus.Synchronizing else ShellStatus.Live)
                else enrich(item.snapshot, roots)
            }
            is ShellUnknown -> unknown++
            else -> if (reducer.apply(item)) {
                state = state.copy(data = reducer.data, status = statusWhileFollowing(), error = null)
                if (item is ShellThreadRemoved) removed(item)
            }
        }
        // The rows stay on screen, but the next resume loads them again first.
        if (required) origin = null
        publish()
        return required
    }

    /** Those between two snapshots are few; if they are not, whoever asks reads everything again. */
    private fun removed(item: ShellThreadRemoved) {
        val all = state.removedAt + (item.threadId to item.sequence)
        state = if (all.size <= MOST_REMOVED) state.copy(removedAt = all) else state.copy(removedAt = emptyMap(), generation = nextGeneration())
    }

    private fun statusWhileFollowing() = if (awaitingCompletion) ShellStatus.Synchronizing else ShellStatus.Live

    /** False when there are no rows yet: a marker without a snapshot would leave the shell synchronizing, so it is loaded (shell.ts at 2fe9f932). */
    private fun synchronized(through: Long?): Boolean {
        if (state.data == null) return false
        val wasWaiting = awaitingCompletion
        awaitingCompletion = false
        // Events the server left out of a resumed replay would otherwise leave a gap that forces a full reload later.
        val data = if (wasWaiting && resumed && through != null && reducer.advance(through)) reducer.data else state.data
        // A cached shell that caught up is as current as a snapshot.
        state = state.copy(data = data, status = ShellStatus.Live, error = null, generation = if (state.generation == 0L) nextGeneration() else state.generation)
        return true
    }

    private fun install(snapshot: ShellSnapshot, identity: ShellIdentity?, status: ShellStatus) {
        reducer.install(snapshot)
        state = ShellState(reducer.data, status, null, nextGeneration())
        origin = identity?.let { ShellOrigin(it, now()) }
    }

    private fun enrich(snapshot: ShellSnapshot, roots: List<String>) {
        reducer.enrich(snapshot, roots)
        state = state.copy(data = reducer.data, status = statusWhileFollowing(), error = null)
    }

    /** No socket has confirmed an HTTP snapshot, so it never makes the shell live. */
    fun installFromHttp(snapshot: ShellSnapshot, identity: ShellIdentity?) {
        val disconnected = state.status == ShellStatus.Empty || state.status == ShellStatus.Cached
        install(snapshot, identity, if (disconnected) ShellStatus.Cached else ShellStatus.Synchronizing)
        publish()
    }

    fun setStatus(status: ShellStatus, error: String? = state.error) {
        if (status == state.status && error == state.error) return
        state = state.copy(status = status, error = error)
        publish()
    }

    private fun publish() {
        if (state === told) return
        val rowsChanged = state.data !== told.data
        told = state
        val change = reducer.takeChanges()
        if (!change.isEmpty && !unsaved.everything) unsaved += change
        listener.changed(state, change)
        if (rowsChanged) persistable()
    }

    fun takeUnsaved(): ShellChange = unsaved.also { unsaved = ShellChange.EMPTY }

    private companion object {
        const val MOST_REMOVED = 256

        /** Shared, so that a shell built anew never has a generation another one had. */
        var lastGeneration = 0L

        @Synchronized
        fun nextGeneration() = ++lastGeneration
    }
}
