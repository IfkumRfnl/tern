// Ported from T3 Code packages/client-runtime/src/state/shell.ts at 58a4e59 (MIT, see NOTICE); the synchronization
// watchdog (SHELL_SYNC_COMPLETION_TIMEOUT, armSyncWatchdog) from the same file at 2fe9f932.
package dev.terncode.sync.shell

import dev.terncode.sync.Cancellable
import dev.terncode.sync.ShellLoad
import dev.terncode.sync.ShellRequest
import dev.terncode.sync.ShellSubscription
import dev.terncode.sync.StreamFailure
import dev.terncode.sync.StreamSink
import dev.terncode.sync.SyncPorts
import dev.terncode.sync.retryDelay

/**
 * The inbox of one environment: shows the cached rows, loads or resumes them, follows the stream, keeps them.
 * Everything runs on the environment's sync thread.
 */
class ShellSession(private val ports: SyncPorts, listener: ShellListener) {
    private val told = ShellListener { state, change -> if (!closed) ports.guarded("tell of the inbox") { listener.changed(state, change) } }
    private var core = newCore(ShellState.EMPTY)
    private var opened = false
    private var closed = false
    private var connected = false
    private var identity: ShellIdentity? = null

    private var attempt = 0
    private var stream: Cancellable? = null
    private var retry: Cancellable? = null
    private var watchdog: Cancellable? = null
    private var failures = 0

    /** Since when values come. The waits start anew when that lasts (ThreadKnowledge has the same). */
    private var workedAt = NEVER

    /** How often in a row the server wanted the rows to be loaded anew. */
    private var refusals = 0
    private var early: EarlyLoad? = null

    private var saveTimer: Cancellable? = null
    private var saved: CachedShell? = null
    private var dirty = false

    /** What the stream or HTTP of this visit brought. Rows that only came from the cache are not written back. */
    private var live = false

    val state: ShellState get() = core.state

    /** The sequence of the last applied value; 0 before any. */
    val cursor: Long get() = state.data?.sequence ?: 0

    val unknownValues: Int get() = core.unknown

    private fun newCore(state: ShellState) = ShellCore(state, told, ports.clock::nowMillis).also { it.persistable = ::queueSave }

    fun open() = ports.store.loadShell { cached ->
        if (opened || closed) return@loadShell
        opened = true
        if (cached != null && state.data == null) {
            core = newCore(ShellState(cached.data, ShellStatus.Cached)).also { it.origin = cached.origin }
            saved = cached
            told.changed(state, ShellChange(true, emptySet(), emptySet()))
        }
        if (connected) start() else core.setStatus(ShellStatus.Synchronizing, null)
    }

    /**
     * The machine answered and said what it is, the socket is not open yet: the rows are asked for at once. The
     * subscription uses the answer if the configuration agrees with [identity]. Rows that can resume are not asked for: the
     * socket brings what is new, and the answer would only hold it up (T3 state/environmentShells.ts at e0515198b2).
     */
    fun prepared(identity: ShellIdentity) {
        if (closed || early != null && early?.identity == identity) return
        early?.cancel()
        // Values of a socket that closed must not land on the rows this loads.
        endAttempt()
        early = null
        if (opened && state.data != null && canResume(identity)) return
        early = EarlyLoad(identity).also { it.start() }
    }

    /** A socket is open. Without [identity] its rows can be shown but not resumed. */
    fun connected(identity: ShellIdentity?) {
        if (closed) return
        connected = true
        refusals = 0
        failures = 0
        workedAt = NEVER
        this.identity = identity
        if (core.state.status != ShellStatus.Live) core.setStatus(ShellStatus.Synchronizing, null)
        if (opened) start()
    }

    fun connecting() {
        if (!closed) core.setStatus(ShellStatus.Synchronizing, null)
    }

    fun disconnected() {
        if (closed) return
        connected = false
        early?.cancel()
        early = null
        endAttempt()
        core.awaitingCompletion = false
        core.setStatus(ShellState.statusWithoutLiveData(state.data))
        flush()
    }

    fun resubscribe() {
        if (connected && opened) start()
    }

    /** What waits is written; nothing is told, saved or asked after this. */
    fun close() {
        if (closed) return
        endAttempt()
        early?.cancel()
        early = null
        connected = false
        flush()
        closed = true
    }

    private fun endAttempt() {
        attempt++
        stream?.cancel()
        stream = null
        retry?.cancel()
        retry = null
        watchdog?.cancel()
        watchdog = null
    }

    /**
     * A subscription that stays open and never says `synchronized` would leave the rows behind until the next socket: the
     * ping of the socket goes on while the stream hangs. After [SYNC_LIMIT] the rows are loaded anew (T3 `armSyncWatchdog`).
     */
    private fun armWatchdog() {
        watchdog?.cancel()
        val mine = attempt
        watchdog = ports.clock.after(SYNC_LIMIT) {
            if (mine != attempt || !connected || !core.awaitingCompletion) return@after
            endAttempt()
            core.origin = null
            core.awaitingCompletion = false
            core.setStatus(ShellState.statusWithoutLiveData(state.data), SYNC_ERROR)
            later(retryDelay(failures++))
        }
    }

    private fun later(delay: Long) {
        retry?.cancel()
        retry = ports.clock.after(delay) {
            retry = null
            if (connected) start()
        }
    }

    private fun start() {
        endAttempt()
        val mine = attempt
        val load = early
        early = null
        if (load == null) return begin(null)
        load.await(canResume()) { answer -> if (mine == attempt) begin(answer.takeIf { load.identity == identity }) }
    }

    /** [loaded] is what an early load brought, if it may be used. */
    private fun begin(loaded: ShellLoad?) {
        core.awaitingCompletion = true
        core.setStatus(ShellStatus.Synchronizing, null)
        armWatchdog()
        // Rows of a recent snapshot of the same server resume from their cursor. Anything else is loaded first, so that a
        // valid cursor cannot preserve stale rows.
        if (loaded is ShellLoad.Present) return subscribe(resumesHeld = false, loaded.snapshot.projectIdentities, afterLoad = true)
        if (state.data != null && canResume()) return subscribe(resumesHeld = true, null, afterLoad = false)
        if (loaded != null) return subscribe(resumesHeld = false, null, afterLoad = false)
        val mine = attempt
        ports.http.shell(request(identity)) { answer ->
            if (mine != attempt) return@shell
            if (answer is ShellLoad.Present) install(answer, identity)
            if (mine == attempt) subscribe(resumesHeld = false, (answer as? ShellLoad.Present)?.snapshot?.projectIdentities, afterLoad = answer is ShellLoad.Present)
        }
    }

    /** [live] first: what is told is also kept. */
    private fun install(answer: ShellLoad.Present, identity: ShellIdentity?) {
        live = true
        core.installFromHttp(answer.snapshot, identity)
    }

    private fun request(of: ShellIdentity?) = ShellRequest(
        of?.omitIdleSubagents == true,
        of?.omitOlderSettled == true,
        state.data?.sequence?.takeIf { canResume(of) },
    )

    private fun canResume(of: ShellIdentity? = identity): Boolean {
        val origin = core.origin ?: return false
        val age = ports.clock.nowMillis() - origin.snapshotAt
        return origin.identity == of && age >= 0 && age < RESUME_MAX_AGE
    }

    private fun subscribe(resumesHeld: Boolean, identities: String?, afterLoad: Boolean) {
        val mine = attempt
        val sink = object : StreamSink<ShellInput> {
            override fun received(values: List<ShellInput>) {
                if (mine == attempt) receive(values)
            }

            override fun failed(failure: StreamFailure) {
                if (mine == attempt) ended(failure)
            }
        }
        val after = state.data?.sequence?.takeIf { resumesHeld || afterLoad }
        core.resumed = after != null
        val request = ShellSubscription(after, resumesHeld, identities.takeIf { afterLoad }, identity?.omitIdleSubagents == true, identity?.omitOlderSettled == true)
        val started = ports.transport.subscribeShell(request, sink)
        if (mine == attempt) stream = started else started.cancel()
    }

    private fun receive(values: List<ShellInput>) {
        live = true
        val mine = attempt
        val required = core.receive(values, identity)
        if (workedAt == NEVER) workedAt = ports.clock.elapsedMillis()
        if (mine != attempt) return
        if (!core.awaitingCompletion) {
            watchdog?.cancel()
            watchdog = null
        }
        if (!required) {
            if (!core.awaitingCompletion) refusals = 0
            return
        }
        // At once the first time. A server that never resumes must not be asked in a circle.
        if (refusals++ == 0) start() else {
            endAttempt()
            later(retryDelay(refusals))
        }
    }

    private fun ended(failure: StreamFailure) {
        endAttempt()
        core.awaitingCompletion = false
        // A replay that cannot be read fails the same way from the same cursor: the rows are loaded anew.
        if (failure !is StreamFailure.Refused) core.origin = null
        core.setStatus(ShellState.statusWithoutLiveData(state.data), SYNC_ERROR)
        if (workedAt != NEVER && ports.clock.elapsedMillis() - workedAt >= STABLE) failures = 0
        workedAt = NEVER
        if (failure !is StreamFailure.Refused || !failure.authorization) later(retryDelay(failures++))
    }

    private fun queueSave() {
        if (!live || closed) return
        dirty = true
        if (saveTimer == null) saveTimer = ports.clock.after(if (saved == null) FIRST_SAVE else SAVE_PAUSE, ::saveDue)
    }

    private fun saveDue() {
        saveTimer = null
        flush()
    }

    /** Writes what is waiting. A cursor that moved over unchanged rows is not worth a write. */
    fun flush() {
        saveTimer?.cancel()
        saveTimer = null
        val data = state.data
        if (closed || !dirty || data == null) return
        dirty = false
        val last = saved
        val next = CachedShell(data, core.origin)
        val sameRows = last != null && last.origin == next.origin && data.sequence >= last.data.sequence &&
            data.threads === last.data.threads && data.projects === last.data.projects && data.olderSettled == last.data.olderSettled
        if (sameRows) return
        saved = next
        val change = core.takeUnsaved()
        ports.guarded("save the inbox") { ports.store.saveShell(next, change) }
    }

    /** One request started before the socket was open. */
    private inner class EarlyLoad(val identity: ShellIdentity) {
        private var answer: ShellLoad? = null
        private var waiting: ((ShellLoad) -> Unit)? = null
        private var request: Cancellable? = null
        private var grace: Cancellable? = null
        private var over = false

        fun start() {
            request = ports.http.shell(request(identity)) { load ->
                if (over) return@shell
                if (load is ShellLoad.Present) install(load, identity)
                answer = load
                waiting?.let { finish(it, load) }
            }
        }

        /** Rows that can resume wait a short while only: a proxy that swallows requests must not hold the connection up. */
        fun await(resumable: Boolean, done: (ShellLoad) -> Unit) {
            answer?.let { return finish(done, it) }
            waiting = done
            if (resumable) grace = ports.clock.after(GRACE) { finish(done, ShellLoad.Failed) }
        }

        private fun finish(done: (ShellLoad) -> Unit, load: ShellLoad) {
            cancel()
            done(load)
        }

        fun cancel() {
            over = true
            waiting = null
            grace?.cancel()
            request?.cancel()
        }
    }

    private companion object {
        const val SYNC_ERROR = "Could not synchronize environment data."

        /** Replay does not refresh rows that left the window or that the server rebuilt, so drift grows with age. */
        const val RESUME_MAX_AGE = 12L * 60 * 60 * 1000

        /** T3's, once the socket is open. */
        const val GRACE = 30L

        /** T3 `SHELL_SYNC_COMPLETION_TIMEOUT`. */
        const val SYNC_LIMIT = 30_000L
        const val STABLE = 30_000L
        const val NEVER = Long.MIN_VALUE
        const val FIRST_SAVE = 500L
        const val SAVE_PAUSE = 10_000L
    }
}
