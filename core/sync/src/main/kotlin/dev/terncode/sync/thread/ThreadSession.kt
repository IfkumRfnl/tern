// Ported from T3 Code packages/client-runtime/src/state/threads.ts at 58a4e59 (MIT, see NOTICE).
package dev.terncode.sync.thread

import dev.terncode.sync.Cancellable
import dev.terncode.sync.StreamFailure
import dev.terncode.sync.StreamSink
import dev.terncode.sync.SyncPorts
import dev.terncode.sync.ThreadLoad
import dev.terncode.sync.ThreadSubscription
import dev.terncode.sync.retryDelay

/** The state of a thread that was left, so that coming back is instant and resumes where it was. */
class ThreadResume internal constructor(internal val state: ThreadState, internal val cursor: Long, internal val acceptsBounded: Boolean) {
    internal val isLive: Boolean get() = state.status == ThreadStatus.Live && state.data != null

    /** As it is shown before the stream says anything. */
    internal fun shown(): ThreadState {
        val status = if (state.status == ThreadStatus.Deleted || isLive) state.status else ThreadState.statusWithoutLiveData(state.data)
        return ThreadState(state.data, status, null, state.history.copy(loading = false, error = null), cursor)
    }
}

/** At most one task that waits. */
private class Waiting(private val ports: SyncPorts) {
    private var task: Cancellable? = null
    val isOn: Boolean get() = task != null

    fun after(millis: Long, then: () -> Unit) {
        cancel()
        task = ports.clock.after(millis) {
            task = null
            then()
        }
    }

    fun cancel() {
        task?.cancel()
        task = null
    }
}

/**
 * One thread of one environment: opens it from the cache, follows its stream, resumes or asks for a snapshot, keeps it.
 * Everything runs on the environment's sync thread. After [close] nothing is told, saved or asked, whatever still arrives.
 */
class ThreadSession(private val threadId: String, private val ports: SyncPorts, listener: ThreadListener) {
    private val told = ThreadListener { state, change -> if (!closed) ports.guarded("tell of a thread") { listener.changed(state, change) } }
    private var opened = false
    private var closed = false
    private var core = ThreadCore(ThreadState.EMPTY, told)
    private var saver = ThreadSaver(core, ports, null)
    private var history = loader()

    private var connected = false
    private var pagedSnapshots = false
    private var attempt = 0
    private var stream: Cancellable? = null
    private val retry = Waiting(ports)

    /** What a resume would not repair: the next subscription asks for a snapshot. */
    private var forceSnapshot = false
    private var resuming = false
    private var resumingLive = false

    /** A cold open tries the socket once. Later ones ask HTTP, which also tells a missing thread from a failed load. */
    private var socketOpenTried = false
    private var socketOnlyOpen = false
    private var acceptsBounded = true
        set(value) { saver.acceptsBounded = value.also { field = it } }
    private var httpMisses = 0
    private var recheckDeletion = false
    private val known = ThreadKnowledge()

    /** The stream was refused: HTTP is asked whether the thread is still there. */
    private var isRefused = false

    /** Values of this attempt arrived. */
    private var isHeard = false
    internal var interest = ThreadInterest.SHOWN

    val state: ThreadState get() = core.state

    /** The sequence of the last applied value; what a new subscription resumes after. */
    val cursor: Long get() = core.cursor

    val unknownValues: Int get() = core.unknown
    internal val lookUp: LookUp get() = when {
        !connected || closed -> LookUp.Open
        // What is not in the state then is not on the server either.
        else -> known.lookUp(isCaughtUp = core.isCaughtUp && state.data != null)
    }

    /** Whether what is here is all there was when it was asked last. A thread that is come back to is live before that. */
    val isCaughtUp: Boolean get() = opened && !closed && core.isCaughtUp && state.data != null

    private val waitingForSync = LinkedHashSet<() -> Unit>()

    /** Once, even on a warm resume where the synchronized marker changes no visible state. */
    fun whenCaughtUp(done: () -> Unit): Cancellable {
        if (isCaughtUp) done() else if (!closed) waitingForSync += done
        return Cancellable { waitingForSync.remove(done) }
    }

    /** Asked, and nothing came: no value, no failure. */
    internal val isSilent: Boolean get() = connected && opened && !closed && !retry.isOn && !isHeard

    internal val reducer: ThreadReducer get() = core.reducer

    /** How many windows there were. */
    internal val installs: Int get() = core.installs

    private fun loader() = HistoryLoader(threadId, core, ports.http) { closed }

    /** Once. */
    fun open(resume: ThreadResume? = null) {
        if (opened || closed) return
        if (resume != null && !ThreadKnowledge.lacksPendingQuestion(resume.state.data)) {
            opened = true
            recheckDeletion = resume.state.status == ThreadStatus.Deleted
            resumingLive = resume.isLive
            acceptsBounded = resume.acceptsBounded
            begin(resume.shown(), null)
            return
        }
        ports.store.loadThread(threadId) { cached ->
            if (opened || closed) return@loadThread
            opened = true
            val usable = cached?.takeIf { !ThreadKnowledge.lacksPendingQuestion(it.data) }
            begin(usable?.shown() ?: ThreadState.EMPTY, usable)
        }
    }

    private fun begin(initial: ThreadState, cached: CachedThread?) {
        core = ThreadCore(initial, told)
        core.reducer.restoreCachedVisibility()
        core.reducer.data?.let { if (it !== initial.data) core.replaceData(it) }
        saver = ThreadSaver(core, ports, cached)
        saver.acceptsBounded = acceptsBounded
        history = loader()
        core.snapshotArrived = {
            forceSnapshot = false
            readable()
        }
        core.persistable = { saver.queue() }
        core.deleted = {
            known.isGone = true
            saver.discard(threadId)
        }
        // A subagent can settle without an event a replay would carry.
        forceSnapshot = initial.data?.records?.subagents?.any { isWorkActive(it.status) } == true
        core.reducer.takeChanges()
        told.changed(core.state, ThreadChange.EVERYTHING)
        if (connected) start()
    }

    /** A socket is open. [pagedSnapshots]: the server sends the same bounded window over it as over HTTP. */
    fun connected(pagedSnapshots: Boolean) {
        if (closed) return
        connected = true
        this.pagedSnapshots = pagedSnapshots
        known.newConnection()
        if (opened) start()
    }

    /** A connection is being made. */
    fun connecting() {
        if (closed || state.status == ThreadStatus.Deleted || state.error != null) return
        core.setStatus(ThreadStatus.Synchronizing, null)
        core.publish()
    }

    fun disconnected() {
        if (closed) return
        connected = false
        known.newConnection()
        endAttempt()
        core.awaitingCompletion = false
        if (state.status != ThreadStatus.Deleted) core.setStatus(ThreadState.statusWithoutLiveData(state.data))
        core.publish()
        announce()
    }

    /** Any doubt, such as the app coming back to the foreground: subscribe again from the cursor. */
    fun resubscribe() {
        if (connected && opened && !closed) start()
    }

    fun loadEarlier(throughEntryId: String? = null, done: (HistoryResult) -> Unit) = history.loadEarlier(throughEntryId, done)

    /** The work behind the collapsed row [anchorItemId]. */
    fun loadWork(anchorItemId: String, done: (HistoryResult) -> Unit) = history.loadWork(anchorItemId, done)

    /** Leaves the thread: writes what waits, and that is the last. The result, if there is one, brings it back at once. */
    fun close(): ThreadResume? {
        if (closed) return null
        endAttempt()
        saver.close()
        closed = true
        waitingForSync.clear()
        connected = false
        // A 404 also means "not created yet": only a delete event may outlive this visit.
        return if (!opened || httpMisses > 0) null else ThreadResume(state, cursor, acceptsBounded)
    }

    /** Writes what is waiting, as when the app goes to the background. */
    fun flush() = saver.flush()

    private fun endAttempt() {
        attempt++
        isHeard = false
        stream?.cancel()
        stream = null
        retry.cancel()
        core.startAttempt()
    }

    private fun later(delay: Long) = retry.after(delay) { if (connected) start() }

    private fun announce() {
        if (waitingForSync.isNotEmpty() && isCaughtUp) {
            for (done in waitingForSync.toList()) {
                if (waitingForSync.remove(done)) ports.guarded("thread caught up", done)
            }
        }
        if (!closed && known.isNew(lookUp)) interest.lookedUp()
    }

    private fun start() {
        endAttempt()
        val mine = attempt
        // A delete event ended this thread: it is not subscribed again.
        if (state.status == ThreadStatus.Deleted && httpMisses == 0 && !recheckDeletion) {
            known.isGone = true
            known.repeated()
            return announce()
        }
        core.awaitingCompletion = true
        if (!resumingLive && state.status != ThreadStatus.Deleted) core.setStatus(ThreadStatus.Synchronizing, state.error.takeIf { known.isNewer })
        resumingLive = false
        core.publish()
        announce()
        // Whoever was told may have left.
        if (mine != attempt) return
        socketOnlyOpen = !recheckDeletion && state.data == null && pagedSnapshots && !socketOpenTried
        if (socketOnlyOpen) socketOpenTried = true
        if ((state.data != null && !isRefused) || socketOnlyOpen) return subscribe()
        ports.http.thread(threadId) {
            if (mine == attempt) loaded(it)
            announce()
        }
    }

    private fun loaded(load: ThreadLoad) {
        isRefused = false
        when (load) {
            is ThreadLoad.Present -> {
                httpMisses = 0
                recheckDeletion = false
                known.isGone = false
                if (load.snapshot.history != null) acceptsBounded = true
                // After a refusal what is here is as good: only whether the thread is there was asked.
                if (state.data == null) install(load.snapshot) else subscribe()
            }
            // Also "not created yet": ask again while the thread is open. Only a delete event outlives this visit.
            ThreadLoad.Missing -> {
                known.isGone = true
                known.repeated()
                if (recheckDeletion) {
                    recheckDeletion = false
                    return
                }
                if (state.status != ThreadStatus.Deleted) core.setDeleted()
                if (connected) later(retryDelay(httpMisses++))
            }
            ThreadLoad.Unavailable -> if (recheckDeletion) known.failed(ports.clock.elapsedMillis(), interest)?.let(::later) else subscribe()
        }
    }

    private fun install(snapshot: ThreadInput.Snapshot) {
        val mine = attempt
        readable()
        core.install(snapshot)
        core.commit()
        if (mine == attempt) subscribe()
    }

    private fun readable() {
        if (known.isNewer) core.setStatus(state.status, null)
        known.snapshotCame()
    }

    private fun subscribe() {
        resuming = state.data != null && !forceSnapshot
        val mine = attempt
        val sink = object : StreamSink<ThreadInput> {
            override fun received(values: List<ThreadInput>) {
                if (mine == attempt) receive(values)
            }

            override fun failed(failure: StreamFailure) {
                if (mine == attempt) ended(failure)
            }
        }
        val started = ports.transport.subscribeThread(ThreadSubscription(threadId, if (resuming) core.cursor else null, acceptsBounded), sink)
        if (mine == attempt) stream = started else started.cancel()
    }

    private fun receive(values: List<ThreadInput>) {
        val mine = attempt
        isHeard = true
        try {
            core.receive(values)
            if (core.isCaughtUp) known.worked(ports.clock.elapsedMillis())
        } catch (e: RuntimeException) {
            ports.problems.happened("apply a value", e)
            // The state is still the last commit, but the stream cannot be followed from there: ask for all of it.
            forceSnapshot = true
            if (mine == attempt) backOff(StreamFailure.Defect)
        }
        announce()
    }

    private fun ended(failure: StreamFailure) {
        val isBar = failure is StreamFailure.Refused && failure.authorization
        val retryOverHttp = socketOnlyOpen && state.data == null && !isBar
        val isFirstValue = !isHeard && !resuming
        endAttempt()
        if (retryOverHttp) {
            socketOnlyOpen = false
            return start()
        }
        known.ended(failure, isFirstValue)
        if (failure is StreamFailure.Refused) isRefused = !isBar
        else {
            forceSnapshot = true
            // A replay that cannot be read fails the same way from the same cursor: a snapshot, at once.
            if (resuming) {
                resuming = false
                return start()
            }
        }
        backOff(failure)
        announce()
    }

    private fun backOff(failure: StreamFailure) {
        endAttempt()
        core.awaitingCompletion = false
        val status = if (state.status == ThreadStatus.Deleted) state.status else ThreadState.statusWithoutLiveData(state.data)
        val delay = known.failed(ports.clock.elapsedMillis(), interest)
        val mine = attempt
        core.setStatus(status, known.message(failure))
        core.publish()
        if (mine != attempt) return
        if (delay != null) later(delay)
        if (!known.isBarred) interest.failed()
    }

    /** After Stop: asks the server about work that still looks active. */
    fun reconcilePendingWork(done: () -> Unit = {}) = PendingWork(threadId, core, saver, ports) { closed }.reconcile(done)
}
