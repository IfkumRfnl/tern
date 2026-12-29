package dev.terncode.live

import dev.terncode.calls.MachineCalls
import dev.terncode.calls.Told
import dev.terncode.calls.get
import dev.terncode.calls.value
import dev.terncode.feature.thread.sync.StepDetails
import dev.terncode.feature.thread.sync.SyncView
import dev.terncode.feature.thread.sync.changeOf
import dev.terncode.feature.thread.view.MachineMark
import dev.terncode.feature.thread.view.Outgoing
import dev.terncode.feature.thread.view.StepContent
import dev.terncode.feature.thread.view.StoredTail
import dev.terncode.feature.thread.view.TailStore
import dev.terncode.feature.thread.view.ThreadAction
import dev.terncode.feature.thread.view.ThreadFrame
import dev.terncode.feature.thread.view.ThreadSource
import dev.terncode.feature.thread.view.ThreadWatcher
import dev.terncode.protocol.decode.direct.DecodeException
import dev.terncode.protocol.decode.direct.DirectDecoder
import dev.terncode.protocol.model.TurnItem
import dev.terncode.sync.Cancellable
import dev.terncode.sync.HistoryLoad
import dev.terncode.sync.HistoryRequest
import dev.terncode.sync.ShellLoad
import dev.terncode.sync.ShellRequest
import dev.terncode.sync.ShellSubscription
import dev.terncode.sync.StreamFailure
import dev.terncode.sync.StreamSink
import dev.terncode.sync.SyncHttp
import dev.terncode.sync.SyncPorts
import dev.terncode.sync.SyncProblems
import dev.terncode.sync.SyncStore
import dev.terncode.sync.SyncTransport
import dev.terncode.sync.ThreadLoad
import dev.terncode.sync.ThreadSubscription
import dev.terncode.sync.shell.CachedShell
import dev.terncode.sync.shell.ShellChange
import dev.terncode.sync.shell.ShellInput
import dev.terncode.sync.thread.CachedThread
import dev.terncode.sync.thread.ThreadChange
import dev.terncode.sync.thread.ThreadInput
import dev.terncode.sync.thread.ThreadListener
import dev.terncode.sync.thread.ThreadSession
import dev.terncode.sync.thread.ThreadState
import dev.terncode.sync.thread.ThreadStatus
import dev.terncode.sync.thread.HistoryResult
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A thread of a machine this phone is not paired with, read through [via], which is linked to it. Nothing of it is stored or sent. */
internal class LinkedThread(private val backend: Backend, private val via: String, private val env: String, private val id: String, private val label: String, title: String) : ThreadSource, AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val calls: MachineCalls = backend.calls(via)
    private val watchers = CopyOnWriteArrayList<ThreadWatcher>()
    private val frames = MutableStateFlow(ThreadFrame(title.ifEmpty { "Thread" }, "", MachineMark(label, 0, true), behind = true))

    /** Why it is not to be had. */
    val trouble = MutableStateFlow("")
    override val frame: StateFlow<ThreadFrame> get() = frames
    override val outgoing: StateFlow<List<Outgoing>> = MutableStateFlow(emptyList())
    override val tails: TailStore = NoTails

    @Volatile
    private var latest: ThreadState = ThreadState.EMPTY

    // Sync thread.
    private var session: ThreadSession? = null

    init {
        backend.on(via, { trouble.value = "The machine is not there" }) { machine ->
            val ports = SyncPorts(Transport(machine), Http(machine), NoStore, machine.sync, SyncProblems { _, _ -> })
            val s = ThreadSession(id, ports, ThreadListener(::changed))
            session = s
            s.open()
            scope.launch { calls.online.collect { on -> machine.post { if (on) s.connected(true) else s.disconnected() } } }
        }
    }

    private fun changed(state: ThreadState, change: ThreadChange) {
        latest = state
        val thread = state.data?.thread
        frames.value = frames.value.copy(title = thread?.title?.ifEmpty { null } ?: frames.value.title, behind = state.status != ThreadStatus.Live && state.status != ThreadStatus.Deleted && trouble.value.isEmpty())
        for (w in watchers) w.changed(SyncView(state, id), changeOf(change))
    }

    override fun watch(watcher: ThreadWatcher): AutoCloseable {
        backend.on(via, {}) {
            watchers += watcher
            watcher.changed(SyncView(latest, id), changeOf(ThreadChange.EVERYTHING))
        }
        return AutoCloseable { watchers -= watcher }
    }

    override fun dispatch(action: ThreadAction) {
        when (action) {
            ThreadAction.LoadEarlier -> backend.on(via, {}) { session?.loadEarlier { } }
            is ThreadAction.LoadThrough -> backend.on(via, {}) { session?.loadEarlier(action.messageId) { } }
            is ThreadAction.LoadWork -> backend.on(via, { action.done(false) }) { session?.loadWork(action.itemId) { r -> action.done(r !is HistoryResult.Failed) } ?: action.done(false) }
            else -> Unit
        }
    }

    override fun detail(itemId: String, tell: (StepContent) -> Unit): AutoCloseable {
        val item = latest.data?.items?.lastOrNull { it.id == itemId }
        val known = item?.let(StepDetails::known)
        if (known != null) {
            tell(known)
            return AutoCloseable { }
        }
        tell(StepContent.Waiting)
        val job = scope.launch { tell(StepDetails.answered(ask(itemId))) }
        return AutoCloseable { job.cancel() }
    }

    private suspend fun ask(itemId: String): TurnItem? {
        val item = calls.ask("peerLinks.threadItem", of { put("itemId", itemId) }).value["item"] as? JsonObject ?: return null
        return runCatching { DirectDecoder.turnItem(item.toString()) }.getOrNull()
    }

    private fun of(more: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject {
        put("environmentId", env)
        put("threadId", id)
        more()
    }

    /** It is tried again at once. */
    fun again() {
        trouble.value = ""
        backend.on(via, {}) {
            session?.disconnected()
            if (calls.online.value) session?.connected(true)
        }
    }

    private inner class Transport(private val machine: Machine) : SyncTransport {
        override fun subscribeThread(request: ThreadSubscription, sink: StreamSink<ThreadInput>): Cancellable {
            val job = scope.launch {
                calls.follow("peerLinks.subscribeThread", of(), again = false).collect { told ->
                    when (told) {
                        is Told.Value -> {
                            val input = try {
                                ThreadInput.decode(told.value.toString())
                            } catch (_: DecodeException) {
                                null
                            }
                            // A linked read asks for no completion marker: what a snapshot says is current.
                            machine.post { if (input == null) sink.failed(StreamFailure.Unreadable) else sink.received(if (input is ThreadInput.Snapshot) listOf(input, ThreadInput.Synchronized) else listOf(input)) }
                        }
                        is Told.Refused -> {
                            trouble.value = told.words
                            machine.post { sink.failed(StreamFailure.Refused(told.words)) }
                        }
                        Told.Ended -> machine.post { sink.failed(StreamFailure.Defect) }
                        Told.Began, Told.Lost -> Unit
                    }
                }
            }
            return Cancellable { job.cancel() }
        }

        override fun subscribeShell(request: ShellSubscription, sink: StreamSink<ShellInput>): Cancellable = Cancellable { }

        override fun turnItem(threadId: String, itemId: String, done: (TurnItem?) -> Unit) {
            scope.launch { ask(itemId).let { item -> machine.post { done(item) } } }
        }
    }

    private inner class Http(private val machine: Machine) : SyncHttp {
        /** Only by the stream. */
        override fun thread(threadId: String, done: (ThreadLoad) -> Unit) {
            machine.post { done(ThreadLoad.Unavailable) }
        }

        override fun history(request: HistoryRequest, done: (HistoryLoad) -> Unit) {
            scope.launch {
                val answer = calls.ask("peerLinks.threadHistoryPage", of { put("cursor", request.cursor) }).value
                val page = runCatching { DirectDecoder.historyPage(answer.toString()) }.getOrNull()
                machine.post { done(if (page == null) HistoryLoad.Failed("It did not come") else HistoryLoad.Page(page)) }
            }
        }

        override fun shell(request: ShellRequest, done: (ShellLoad) -> Unit): Cancellable = Cancellable { }
    }

    override fun close() {
        scope.cancel()
        backend.on(via, {}) {
            session?.close()
            session = null
        }
    }

    private object NoTails : TailStore {
        override fun read(): StoredTail? = null
        override fun write(tail: StoredTail) = Unit
    }

    private object NoStore : SyncStore {
        override fun loadThread(threadId: String, done: (CachedThread?) -> Unit) = done(null)
        override fun saveThread(thread: CachedThread, change: ThreadChange) = Unit
        override fun removeThread(threadId: String) = Unit
        override fun loadShell(done: (CachedShell?) -> Unit) = done(null)
        override fun saveShell(shell: CachedShell, change: ShellChange) = Unit
    }
}
