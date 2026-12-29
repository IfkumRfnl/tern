package dev.terncode.feature.thread.fake

import dev.terncode.feature.thread.view.Earlier
import dev.terncode.feature.thread.view.Outgoing
import dev.terncode.feature.thread.view.RowsMoved
import dev.terncode.feature.thread.view.StepContent
import dev.terncode.feature.thread.view.StoredTail
import dev.terncode.feature.thread.view.TailStore
import dev.terncode.feature.thread.view.ThreadAction
import dev.terncode.feature.thread.view.ThreadFrame
import dev.terncode.feature.thread.view.ThreadSource
import dev.terncode.feature.thread.view.ThreadView
import dev.terncode.feature.thread.view.ThreadWatcher
import dev.terncode.feature.thread.view.ViewChange
import dev.terncode.feature.thread.view.ViewPhase
import dev.terncode.protocol.model.AssistantMessageItem
import dev.terncode.protocol.model.Message
import dev.terncode.protocol.model.Run
import dev.terncode.protocol.model.RuntimeRequest
import dev.terncode.protocol.model.TimelineRow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

internal data class FakeView(
    override val rows: List<TimelineRow>,
    override val runs: List<Run> = emptyList(),
    override val requests: List<RuntimeRequest> = emptyList(),
    override val messages: List<Message> = emptyList(),
    override val phase: ViewPhase = ViewPhase.Live,
    override val earlier: Earlier = Earlier(),
    override val sequence: Long = 1,
    override val error: String? = null,
    override val threadId: String = "fake",
) : ThreadView

/** What a thread starts with. [older] are the pages above it, newest first. */
internal class FakeLoad(val view: FakeView, val older: List<List<TimelineRow>> = emptyList())

/** A tail that lives as long as the process, or with [keep] longer. */
internal class FakeTails(private val keep: TailStore? = null) : TailStore {
    @Volatile
    private var there: StoredTail? = null

    override fun read(): StoredTail? = there ?: keep?.read()

    override fun write(tail: StoredTail) {
        there = tail
        keep?.write(tail)
    }
}

/**
 * A thread without a machine. Everything it tells comes from its own thread, as the sync core's would; [load] makes the
 * first view there, after [delayMs].
 */
internal class FakeThreadSource(frame: ThreadFrame, override val tails: TailStore, delayMs: Long, private val load: () -> FakeLoad) : ThreadSource {
    private val sync = Executors.newSingleThreadScheduledExecutor { Thread(it, "fake-sync").apply { isDaemon = true } }
    private val watchers = CopyOnWriteArrayList<ThreadWatcher>()
    private val details = HashMap<String, String>()
    private val frames = MutableStateFlow(frame)
    private val out = MutableStateFlow<List<Outgoing>>(emptyList())
    private var streaming: ScheduledFuture<*>? = null

    @Volatile
    private var view: FakeView? = null
    override val frame: StateFlow<ThreadFrame> get() = frames
    override val outgoing: StateFlow<List<Outgoing>> get() = out

    /** Everything that was asked for. */
    val heard = CopyOnWriteArrayList<ThreadAction>()

    /** On the sync thread. */
    private val older = ArrayDeque<List<TimelineRow>>()

    init {
        sync.schedule({
            val first = load()
            older += first.older
            tell(first.view, ViewChange.EVERYTHING)
        }, delayMs, TimeUnit.MILLISECONDS)
    }

    override fun watch(watcher: ThreadWatcher): AutoCloseable {
        watchers += watcher
        sync.execute { view?.let { watcher.changed(it, ViewChange.EVERYTHING) } }
        return AutoCloseable { watchers -= watcher }
    }

    /** On the sync thread. */
    private fun tell(next: FakeView, change: ViewChange) {
        view = next.copy(sequence = (view?.sequence ?: 0) + 1)
        for (w in watchers) w.changed(view!!, change)
    }

    /** Changes the view there is; [f] says what it changed. */
    fun change(f: (FakeView) -> Pair<FakeView, ViewChange>) {
        sync.execute { view?.let { v -> f(v).let { tell(it.first, it.second) } } }
    }

    fun output(itemId: String, text: String) {
        details[itemId] = text
    }

    /** Writes [text] as a new reply, [hz] times a second for [seconds], each time the whole text so far. */
    fun stream(id: String, text: String, hz: Int, seconds: Float, done: () -> Unit = {}) = sync.execute {
        val v = view ?: return@execute
        val template = Make.agent(id, "x", streaming = true)
        val at = v.rows.size
        tell(v.copy(rows = v.rows + template, runs = listOf(Make.run())), ViewChange(moved = listOf(RowsMoved(at, 0, 1))))
        val ticks = (seconds * hz).toInt().coerceAtLeast(1)
        var k = 0
        streaming = sync.scheduleAtFixedRate({
            k++
            val now = view ?: return@scheduleAtFixedRate
            if (k < ticks) {
                val item = (template.item.withDeferredWork(null) as AssistantMessageItem).also { it.text = text.substring(0, (text.length.toLong() * k / ticks).toInt().coerceAtLeast(1)) }
                tell(now.copy(rows = now.rows.replaced(at, template.with(item))), ViewChange(replaced = intArrayOf(at)))
            } else {
                streaming?.cancel(false)
                tell(now.copy(rows = now.rows.replaced(at, Make.agent(id, text)), runs = emptyList()), ViewChange(replaced = intArrayOf(at)))
                done()
            }
        }, 1000L / hz, 1000L / hz, TimeUnit.MILLISECONDS)
    }

    private fun List<TimelineRow>.replaced(at: Int, row: TimelineRow): List<TimelineRow> = toMutableList().also { it[at] = row }

    override fun dispatch(action: ThreadAction) {
        heard += action
        when (action) {
            ThreadAction.LoadEarlier -> loadEarlier()
            ThreadAction.Stop -> change {
                streaming?.cancel(false)
                val stop = Make.row(Make.item("run_interrupt_result", "stop-${it.sequence}", "message" to "You stopped this run"))
                it.copy(rows = it.rows + stop, runs = emptyList()) to ViewChange(moved = listOf(RowsMoved(it.rows.size, 0, 1)))
            }
            is ThreadAction.RemoveQueued -> change { v -> v.copy(runs = v.runs.filter { it.userMessageId != action.message.id }) to ViewChange() }
            is ThreadAction.Pin -> frames.value = frames.value.copy(pinned = action.on)
            else -> Unit
        }
    }

    private fun loadEarlier() {
        change { v -> if (v.earlier.loading) v to ViewChange() else v.copy(earlier = v.earlier.copy(loading = true)) to ViewChange() }
        sync.schedule({
            val v = view ?: return@schedule
            val page = older.removeFirstOrNull().orEmpty()
            tell(v.copy(rows = page + v.rows, earlier = Earlier(more = older.isNotEmpty())), ViewChange(moved = listOf(RowsMoved(0, 0, page.size))))
        }, PAGE_MS, TimeUnit.MILLISECONDS)
    }

    override fun detail(itemId: String, tell: (StepContent) -> Unit): AutoCloseable {
        val text = details[itemId]
        // A command that goes on says its lines one by one.
        val lines = (text ?: "Nothing was printed").split('\n')
        var n = if (text == null) lines.size else 0
        lateinit var running: ScheduledFuture<*>
        running = sync.scheduleAtFixedRate({
            n = minOf(lines.size, n + 1)
            tell(StepContent.Output(lines.take(n).joinToString("\n")))
            if (n == lines.size) running.cancel(false)
        }, 60, 120, TimeUnit.MILLISECONDS)
        return AutoCloseable { running.cancel(false) }
    }

    private companion object {
        const val PAGE_MS = 350L
    }
}
