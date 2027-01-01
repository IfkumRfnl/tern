package dev.terncode.feature.thread

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.LayoutCoordinates
import dev.terncode.feature.thread.model.ActsBlock
import dev.terncode.feature.thread.model.BlockKey
import dev.terncode.feature.thread.model.Entry
import dev.terncode.feature.thread.model.EntryKind
import dev.terncode.feature.thread.model.Follow
import dev.terncode.feature.thread.model.HistoryAutoLoad
import dev.terncode.feature.thread.model.ListDelta
import dev.terncode.feature.thread.model.Landed
import dev.terncode.feature.thread.model.LastMessage
import dev.terncode.feature.thread.model.MessageJump
import dev.terncode.feature.thread.model.RBlock
import dev.terncode.feature.thread.model.RenderList
import dev.terncode.feature.thread.model.Rendered
import dev.terncode.feature.thread.model.AgentCard
import dev.terncode.feature.thread.model.AgentTone
import dev.terncode.feature.thread.model.LiveRow
import dev.terncode.feature.thread.model.RunNow
import dev.terncode.feature.thread.model.TurnAgents
import dev.terncode.feature.thread.model.Shown
import dev.terncode.feature.thread.model.Standing
import dev.terncode.feature.thread.model.oneLine
import dev.terncode.feature.thread.model.placeAfter
import dev.terncode.feature.thread.text.Drawn
import dev.terncode.feature.thread.text.Look
import dev.terncode.feature.thread.text.Renderer
import dev.terncode.feature.thread.text.TextThread
import dev.terncode.feature.thread.ui.BlockCell
import dev.terncode.feature.thread.ui.Flight
import dev.terncode.feature.thread.ui.HScroll
import dev.terncode.feature.thread.ui.Lift
import dev.terncode.feature.thread.ui.TakeOff
import dev.terncode.feature.thread.view.Earlier
import dev.terncode.feature.thread.view.Outgoing
import dev.terncode.feature.thread.view.Queued
import dev.terncode.feature.thread.view.ThreadAction
import dev.terncode.feature.thread.view.ThreadSource
import dev.terncode.feature.thread.view.ViewPhase
import kotlin.math.roundToInt

/**
 * One open thread: what outlives its screen. Holds the list as it is shown, where it is scrolled to, what is open in it,
 * and the engine that renders it off the main thread. Main thread.
 */
@Stable
class ThreadModel(val source: ThreadSource) {
    internal val renderer = Renderer().also { it.onRefreshed = ::refreshed }
    private val engine = Engine(source, renderer, ::apply)
    internal val list = LazyListState()
    internal val follow = Follow()
    private val shown = Shown()
    internal val workLoads = WorkLoads(::send)

    /** Older history comes as the user scrolls up to it ([historyScrolled]). */
    internal val history = HistoryAutoLoad()
    private val cells = HashMap<BlockKey, BlockCell>()

    /** What still moves the entries to where they stand, and a message on its way from the composer. */
    internal val lift = Lift()
    internal val flight = Flight(this)

    /** When the list first had entries: what comes in the moment after that belongs to the opening, and moves nothing. */
    private var openedAt = 0L

    /** The end was asked for from wherever the list is. */
    private var leaps = false
    private val scrolls = HashMap<BlockKey, HScroll>()

    /** The latest; what is around the list is told by the states below, which change only when they differ. */
    private var rendered: Rendered = Rendered.EMPTY
    internal var run: RunNow? by mutableStateOf(null)

    /** The row at the end while the agent works and nothing else in the list says so: from the tap on Send to the first words. */
    internal var live: LiveRow? by mutableStateOf(null)
        private set

    /** Live lines on the screen: a work group that runs, or [live]. One takes the place of the other without a blink. */
    private var liveLines = 0
    private var liveUntil = 0L
    internal val hasLiveLine: Boolean get() = liveLines > 0 || System.nanoTime() - liveUntil < LIVE_GAP_NANOS

    internal fun liveLine(on: Boolean) {
        liveLines += if (on) 1 else -1
        liveUntil = if (on) 0 else System.nanoTime()
    }

    internal var queue: List<Queued> by mutableStateOf(emptyList())
        private set

    /** Message [id] still waits for the run to end. */
    fun isQueued(id: String): Boolean = queue.any { it.id == id }

    internal var earlier: Earlier by mutableStateOf(Earlier())
        private set
    internal var phase: ViewPhase by mutableStateOf(ViewPhase.Empty)
        private set
    internal var error: String? by mutableStateOf(null)

    /** Pictures of the workspace are fetched again when it changes ([dev.terncode.feature.thread.model.WorkspaceRevision]). */
    internal var workspace: String? by mutableStateOf(null)
        private set

    /** What the list draws. Told to the list by [version], which changes with its items and not with what is in them. */
    internal var items: RenderList = RenderList.EMPTY
        private set
    internal var version by mutableIntStateOf(0)
        private set

    /** The user is not at the end: how many entries came meanwhile. */
    internal var missed by mutableIntStateOf(0)
        private set
    internal var offersJump by mutableStateOf(false)
        private set

    /** The message a menu is open for. */
    internal var held by mutableStateOf<String?>(null)

    /** The words chosen in a message, in place. */
    internal val selection = dev.terncode.feature.thread.ui.TextSelection(this)

    /** The word that is read aloud, in the list. */
    internal val spoken = dev.terncode.feature.thread.ui.SpokenMarks(this)

    /** Where that lies when it is out of sight: -1 above, 1 below, else 0. */
    val spokenAway: Int get() = spoken.away

    fun toSpoken() = spoken.back()

    internal fun itemAt(key: BlockKey): RBlock? = cells[key]?.block

    /** The room above a block in its item, in dp. */
    internal fun cellTop(key: BlockKey): Float = cells[key]?.block?.top ?: 0f

    /** Entries that came while the thread was on screen, and work that was just opened: they fade in. */
    private val fresh = HashSet<String>()

    /** Something in the list was opened or closed; where the list is then is seen after the layout. */
    private var reopened = false

    /** A visible message was drawn anew. */
    internal var onStreamed: () -> Unit = {}

    internal val ticks = StreamTicks()

    /** For the bench build: the list has been given to the screen. */
    var onShown: (entries: Int, first: Boolean) -> Unit = { _, _ -> }

    internal val size: Int get() = items.size

    /** The lines that close the feed, after the entries and the thinking row ([ThreadList]). */
    internal var lines = 0

    /** Items of the list after the entries. */
    internal val after: Int get() = (if (live != null && size > 0) 1 else 0) + lines

    /** The screen knows how wide it is and how it looks. The first call starts the engine. */
    internal fun look(look: Look) {
        val isFirst = renderer.look == null
        renderer.setLook(look)
        if (!isFirst) return again()
        engine.start()
        // Before the first frame: a thread that a message opens begins with it, and it can be drawn from now on.
        setOutgoing(source.outgoing.value)
    }

    fun close() {
        isClosed = true
        engine.close()
    }

    /** The app goes to the background: what is on screen is kept for the next visit. */
    fun keep() = engine.keep()

    // What is shown

    private fun apply(next: Rendered) {
        val first = rendered === Rendered.EMPTY
        rendered = next
        run = next.run
        earlier = next.earlier
        phase = next.phase
        error = next.error
        workspace = next.workspace
        // A thread that is not up to date cannot say yet whether it has them.
        shown.settle(next.queue.mapTo(HashSet()) { it.id }, if (phase == ViewPhase.Live) System.currentTimeMillis() - DELIVERED_MILLIS else 0)
        show(shown.of(next.list))
        think()
        onShown(next.list.entries.size, first)
        landAtLast()
        if (jump.target != null) jumpOn()
        historySynced()
    }

    internal val jump = MessageJump()

    /** The message the last jump landed on, while it is lit. */
    internal var landed by mutableStateOf<Landed?>(null)

    /** Opens the thread at message [messageId]: what is older is loaded first, and a fold that hides it opens. */
    fun jumpTo(messageId: String) {
        jump.start(messageId)
        jumpOn()
    }

    /** The cards of the agents of the run that [key] is the line of. */
    internal fun agentsOf(key: BlockKey): List<AgentCard> {
        val run = shown.sourceOf(rendered.list, key.entry) ?: return emptyList()
        val all = (rendered.list.entries.filter { it.runId == run.runId } + run.inner).distinctBy { it.key }.filter { it.kind == EntryKind.Agent }
        return TurnAgents.activeFirst(all.flatMap { it.agents }) { it.tone == AgentTone.Working }
    }

    /** With [ThreadChoices.opensAtLast]: the last message of the user the list was put to, until a finger takes over. */
    private val last = LastMessage(ThreadChoices.opensAtLast)

    internal fun touched() = last.touched()

    /** T3 "Open threads at your last message": it stands under the bar with its reply below, once, not the end of the thread. */
    private fun landAtLast() {
        if (!last.isWaiting) return
        if (jump.target != null) return touched()
        val at = items.entries.indexOfLast { it.kind == EntryKind.User }
        when (last.seen(items.entries.getOrNull(at)?.key, items.entries.firstOrNull()?.key, rendered.phase == ViewPhase.Live, rendered.earlier)) {
            LastMessage.Step.Stay -> return
            // The end stays in view until the message is there.
            LastMessage.Step.Load -> return send(ThreadAction.LoadEarlier)
            LastMessage.Step.Land -> Unit
        }
        list.requestScrollToItem(items.start(at))
        // Where that is, and whether it is the end after all, the layout says.
        follow.opened(Float.MAX_VALUE)
        reopened = true
        readFollow()
    }

    internal fun openFold(key: String) {
        if (!shown.isFoldOpen(key)) shown.toggleFold(key)
        reopened()
    }

    fun setOutgoing(now: List<Outgoing>) {
        if (now == outgoing) return
        val had = outgoing.mapTo(HashSet()) { it.id }
        outgoing = now
        if (now.isNotEmpty()) touched()
        shown.setOutgoing(now)
        val next = shown.of(rendered.list)
        for (o in now) if (o.id !in had) {
            val words = TakeOff.take(o.id) ?: continue
            next.entries.firstOrNull { it.key == "m:${o.id}" }?.let { flight.start(it, words) }
        }
        show(next)
        think()
        // By then it says that it is being sent, or is no longer held for a thread that never shows it.
        if (now.any { it.id !in had }) later(Shown.SLOW_MILLIS + 50, ::showAgain)
        if (had.any { id -> now.none { it.id == id } }) later(DELIVERED_MILLIS + 50) {
            if (phase == ViewPhase.Live) shown.settle(emptySet(), System.currentTimeMillis() - DELIVERED_MILLIS)
            showAgain()
        }
    }

    private var outgoing: List<Outgoing> = emptyList()

    private fun showAgain() {
        show(shown.of(rendered.list))
        think()
    }

    private fun later(millis: Long, work: () -> Unit) {
        TextThread.main.postDelayed({ if (!isClosed) work() }, millis)
    }

    private var isClosed = false

    /** The message of [e] has arrived: its item draws it from now on, and what stands under it comes up. */
    internal fun arrived(e: Entry) {
        for (b in e.blocks) {
            val cell = cells[b.key] ?: continue
            if (b !is ActsBlock) {
                cell.fade = 1f
                cell.fades = false
            }
            cell.waits = false
        }
    }

    /** Where the item of [key] stands now; null while the list has none. */
    internal fun standing(key: BlockKey): LayoutCoordinates? = cells[key]?.stands

    fun setLimited(run: String?) {
        if (shown.setLimited(run)) show(shown.of(rendered.list))
    }

    private fun think() {
        val was = live != null
        val now = run
        queue = rendered.queue.let { q -> q + shown.queueing.filter { o -> q.none { it.id == o.id } }.map { Queued(it.id, oneLine(it.text), it.text, it.attachments) } }
        live = steady(when {
            // Its line is not in the list: what is done now is said here.
            shown.hidesWork && now?.live == null -> now?.let { LiveRow(it.line.text) } ?: SENDING
            shown.workAbove != null && now?.live == null -> shown.workAbove?.let { LiveRow(it.text.ifEmpty { "Working" }) }
            now != null -> now.live
            else -> SENDING.takeIf { shown.isSending }
        })
        if (live != null != was && follow.follows) toEnd()
    }

    private var startsSince = 0L

    /** That an agent is being started is said only when it takes its time: "Thinking" stays until then. */
    private fun steady(next: LiveRow?): LiveRow? {
        if (next == null || !next.text.startsWith("Starting ")) {
            startsSince = 0
            return next
        }
        val now = System.nanoTime() / 1_000_000
        if (startsSince == 0L) {
            startsSince = now
            later(START_MILLIS, ::think)
        }
        return if (live == SENDING && now - startsSince < START_MILLIS) live else next
    }

    /** It has been on screen for a moment: what comes now is seen coming. */
    internal val isSettled: Boolean get() = openedAt != 0L && System.nanoTime() - openedAt >= OPENING_NANOS

    /** It is above the composer, and the machine has not said yet that it is. */
    internal fun isOnItsWay(id: String): Boolean = rendered.queue.none { it.id == id }

    /** The same list with another look: every visible item is made anew. */
    private fun again() {
        val visible = cells.values.map { it.block }
        TextThread.run {
            for (b in visible) renderer.prepare(b)
            TextThread.main.post { cells.values.forEach { it.refresh() } }
        }
        cells.values.forEach { it.refresh() }
    }

    private fun show(next: RenderList) {
        val before = items
        val delta = ListDelta.between(before, next)
        var grew = !delta.sameItems
        items = next
        if (!delta.sameItems && aboveFirst > 0 && list.firstVisibleItemIndex == 0) stay(before, next)
        for (b in delta.changed) {
            val cell = cells[b.key] ?: continue
            if (heightOf(cell.block) != heightOf(b)) grew = true
            cell.show(b)
            if (b.key.entry == rendered.growing) {
                onStreamed()
                if (ThreadChoices.streamTicks) ticks.grew(b.key.entry, System.nanoTime() / 1_000_000)
            }
        }
        if (openedAt == 0L && next.size > 0) openedAt = System.nanoTime()
        if (!delta.sameItems) {
            version++
            if (before.size > 0) came(before, next)
        }
        if (grew && follow.follows) toEnd()
        // Where other items are now, the layout will say ([ThreadList]).
        if (delta.sameItems) renderer.moveTo(items, firstVisible, lastVisible)
        readFollow()
    }

    /** How high the button above the first item is, in pixels; 0 when it is not there. */
    internal var aboveFirst = 0

    /** What is read stays where it is, whatever comes in above it. */
    private fun stay(before: RenderList, next: RenderList) {
        val seen = list.layoutInfo.visibleItemsInfo.map { Standing(it.index, it.key, it.offset) }
        val density = renderer.look?.density?.density ?: 1f
        val place = placeAfter(seen, aboveFirst, { key -> (key as? BlockKey)?.let(::indexOf) ?: -1 }) { old, new ->
            if (old < before.size) ((next[new].top - before[old].top) * density).roundToInt() else 0
        } ?: return
        if (place.index > 0) list.requestScrollToItem(place.index, -place.offset)
    }

    /** Asked for by the user: what is read stays where it is, also when that is the end. */
    internal fun loadEarlier() {
        follow.moved(-1f, Float.MAX_VALUE)
        readFollow()
        send(ThreadAction.LoadEarlier)
    }

    /** What stands behind all that was there. */
    private fun came(before: RenderList, next: RenderList) {
        val last = before.entries.last().key
        val from = next.entries.indexOfLast { it.key == last } + 1
        if (from == 0) return
        val new = next.entries.subList(from, next.entries.size)
        fresh.clear()
        for (e in new) if (!shown.isOwn(e.key)) fresh += e.key
        follow.grew(new.count { it.kind != EntryKind.Status })
    }

    /** Asked by a new item, once. */
    internal fun isFresh(key: BlockKey) = key.entry in fresh || (reopened && key.entry.startsWith(STEP))

    private fun heightOf(b: RBlock) = (b.drawn as? Drawn)?.height ?: -1

    private val firstVisible: Int get() = list.firstVisibleItemIndex
    private val lastVisible: Int get() = list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: (items.size - 1)

    /** In the frame that comes: measured once, with the end at the end. */
    internal fun toEnd() {
        // The last item of the list, which may be the thinking row or a line after the entries.
        val last = items.size - 1 + after
        if (last >= 0) list.requestScrollToItem(last, FAR)
    }

    /** Asked for by the button, or by a message that the user sent. */
    fun jump() {
        leaps = leftPixels() > 1f
        follow.toEnd()
        toEnd()
        readFollow()
    }

    /**
     * After each layout, before it is drawn. [up]: how far the entries went up in it; null where none of them was there
     * before. While the end is followed they are seen to go there. [grown]: how much higher the list became in it: a composer
     * that gives up its lines and pictures at the tap on Send lets the end down as the message comes in, and only the
     * difference is a way to go.
     */
    internal fun measured(up: Int?, grown: Int) {
        if (!follow.follows || reopened || list.isScrollInProgress || selection.active) return
        val left = leftPixels()
        // Something in the list became higher after it was laid out: a picture that came, a page.
        if (left >= 1f) {
            if (!asksAgain) toEnd()
            asksAgain = !asksAgain
        } else asksAgain = false
        val by = if (up == null) if (leaps) lift.most else 0f else if (up == 0) 0f else (up - grown).toFloat()
        if (left < 1f) leaps = false
        if (by == 0f || !isSettled) return
        lift.push(by)
    }

    private var asksAgain = false

    /** Pixels between the end of the list and the bottom of the screen. */
    internal fun leftPixels(): Float {
        val info = list.layoutInfo
        val last = info.visibleItemsInfo.lastOrNull() ?: return 0f
        if (last.index < info.totalItemsCount - 1) return Float.MAX_VALUE
        return maxOf(0f, (last.offset + last.size - (info.viewportEndOffset - info.afterContentPadding)).toFloat())
    }

    internal fun readFollow() {
        missed = follow.missed
        val density = renderer.look?.density?.density ?: 1f
        offersJump = items.size > 0 && follow.offersJump(leftPixels() / density)
    }

    // Items

    internal fun cell(b: RBlock): BlockCell = cells.getOrPut(b.key) { BlockCell(b, this) }

    /** [b] as it is now, if item [i] is still the same. */
    internal fun newest(i: Int, b: RBlock): RBlock = items.newest(i, b)

    internal fun forget(cell: BlockCell) {
        if (cells[cell.key] === cell) cells.remove(cell.key)
    }

    private fun refreshed(b: RBlock) {
        cells[b.key]?.refresh()
    }

    internal fun scroll(key: BlockKey): HScroll = scrolls.getOrPut(key) { HScroll() }

    internal fun entryOf(key: BlockKey): Entry? {
        val index = indexOf(key)
        return if (index < 0) null else items.entries[items.entryAt(index)]
    }

    /** Only asked for after a tap, and by a screen reader. */
    internal fun indexOf(key: BlockKey): Int {
        for (e in items.entries.indices) {
            val at = items.entries[e].blocks.indexOfFirst { it.key == key }
            if (at >= 0) return items.start(e) + at
        }
        return -1
    }

    // Taps

    internal fun toggleWork(key: BlockKey) {
        val entry = entryOf(key)?.takeIf { it.kind == EntryKind.Work } ?: return
        val source = shown.sourceOf(rendered.list, entry.key) ?: return
        // T3: a group open whose work failed tries again.
        if (workLoads.of(source.key) == WorkLoad.Failed) return workLoads.load(source.key, source.steps.filter { it.deferred }.map { it.id })
        val open = shown.toggleGroup(source)
        if (open) workLoads.load(source.key, source.steps.filter { it.deferred }.map { it.id }) else workLoads.forget(source.key)
        reopened()
    }

    /** The fold of a settled run. Steps of its groups that are not loaded yet come when a group is opened. */
    internal fun toggleFold(key: BlockKey) {
        shown.toggleFold(key.entry)
        reopened()
    }

    /** A long message of the user, whole or folded. */
    internal fun toggleWhole(key: BlockKey) {
        shown.toggleWhole(key.entry)
        reopened()
    }

    internal fun toggleDetails(key: BlockKey) {
        shown.toggleDetails(key)
        reopened()
    }

    internal fun toggleStep(itemId: String) {
        shown.toggleStep(itemId)
        reopened()
    }

    /** What is under the finger stays; what follows it moves. */
    private fun reopened() {
        follow.opened(Float.MAX_VALUE)
        reopened = true
        show(shown.of(rendered.list))
    }

    /** After a layout. */
    internal fun laidOut() {
        fresh.clear()
        if (!reopened) return
        reopened = false
        follow.opened(leftPixels() / (renderer.look?.density?.density ?: 1f))
        readFollow()
    }

    internal fun toggleWrap(b: RBlock) {
        renderer.code.toggleWrap(b.key)
        renderer.remake(b)
    }

    internal fun send(action: ThreadAction) = source.dispatch(action)

    internal companion object {
        /** Farther than any item is high. */
        const val FAR = 10_000_000

        private val SENDING = LiveRow("Thinking")

        /** A message that the machine has shows up in its thread within this, or not as a message: a command has none. */
        private const val DELIVERED_MILLIS = 4_000L
        private const val START_MILLIS = 1_200L
        private const val LIVE_GAP_NANOS = 300_000_000L
        private const val OPENING_NANOS = 300_000_000L

        /** How the keys of steps begin ([Shown]). */
        const val STEP = "s:"
    }
}
