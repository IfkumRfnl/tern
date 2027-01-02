package dev.terncode.feature.thread.model

import dev.terncode.feature.thread.ThreadChoices
import dev.terncode.feature.thread.ToolVisibility
import dev.terncode.feature.thread.view.Earlier
import dev.terncode.feature.thread.view.Queued
import dev.terncode.feature.thread.view.ThreadView
import dev.terncode.feature.thread.view.ViewChange
import dev.terncode.feature.thread.view.ViewPhase
import dev.terncode.protocol.model.RequestStatus
import dev.terncode.protocol.model.Run
import dev.terncode.protocol.model.RunStatus
import dev.terncode.protocol.model.TimelineRow
import dev.terncode.protocol.model.UserMessageItem
import java.time.LocalDate
import java.time.ZoneId

/**
 * The run that goes on. [since] in ms, 0 when it is not known. [live]: the words of the row at the end of the list, "Thinking"
 * or what it waits for; null where the last thing in the list says itself that it goes on, and while it waits for the user.
 */
data class RunNow(val since: Long, val line: StepLine, val live: LiveRow? = null)

/** The words of the live line at the end of the list. */
data class LiveRow(val text: String)

/** A thread as the screen shows it. Immutable. [growing] is the key of the entry that is being written. */
class Rendered(
    val list: RenderList,
    val phase: ViewPhase = ViewPhase.Empty,
    val run: RunNow? = null,
    val queue: List<Queued> = emptyList(),
    val earlier: Earlier = Earlier(),
    val error: String? = null,
    val growing: String? = null,
    /** Changes when the agent may have changed the workspace ([WorkspaceRevision]). */
    val workspace: String? = null,
) {
    companion object {
        val EMPTY = Rendered(RenderList.EMPTY)
    }
}

/**
 * Makes the items of the list from a thread and from what is said to have changed in it. Rows become pieces, neighbouring
 * pieces become entries, entries become blocks; each of the three is kept as long as what it was made of is the same
 * object. No list is compared with another. Text thread only.
 */
internal class Timeline(private val zone: ZoneId, private val folds: Boolean = true, private val today: () -> LocalDate = { LocalDate.now(zone) }) {
    /** [piece] is of [row]; null until it is made. A row that is replaced leaves its piece to be compared. */
    private class Slot(val row: TimelineRow?, val piece: Piece?)

    private val slots = ArrayList<Slot>()
    private val folding = Folding()
    private var entries: List<Entry> = emptyList()
    private var seed: Map<String, Entry> = emptyMap()

    /** How many pieces were made, for the tests: an update must not touch what it does not change. */
    var made = 0
        private set

    /** What was shown of this thread before anything was known of it: blocks that look the same are taken from there. */
    fun startFrom(list: RenderList) {
        seed = list.entries.associateBy { it.key }
        folding.startFrom(list)
    }

    /** The entries that are not made yet, of the view they belong to. */
    private var rest: Rest? = null

    private class Rest(val view: ThreadView, val drafts: List<Draft>, val first: Int, val seed: Map<String, Entry>)

    /** Some older entries are not in the list yet: [more] makes them. */
    val hasRest: Boolean get() = rest != null

    /** The drafts of [entries], and for each row the one it is in. */
    private var drafts: List<Draft> = emptyList()
    private var owners = IntArray(0)
    private val changed = ArrayList<Int>()

    private var day: LocalDate? = null

    /** Since when the thread is a captain, in ms; null for any other. */
    private var captainSince: Long? = null

    /** The run that went on when the entries were made. */
    private var wasActive: String? = null

    /** With [most], a thread that is new here begins with its end: the last entries with so many characters in all. */
    fun apply(view: ThreadView, changes: List<ViewChange>, most: Int = Int.MAX_VALUE): Rendered {
        val since = view.captain?.let { millis(it.promotedAt) ?: 0 }
        // Taking the role, or leaving it, changes what is shown of everything after it.
        val moved = take(view, if (since == captainSince) changes else changes + ViewChange.EVERYTHING)
        captainSince = since
        val before = slots.map { it.piece }
        fill(view, changes.any { it.requests }, changes.any { it.agents })
        // The times of yesterday's messages have their day now.
        val now = today()
        val newDay = now != day
        day = now
        if (newDay || moved || rest != null || !applyInPlace(view, before)) regroup(view, most)
        seed = emptyMap()
        return rendered(view, drafts)
    }

    /** Marks what is another now. Returns whether rows came, went or may have. */
    private fun take(view: ThreadView, changes: List<ViewChange>): Boolean {
        val size = slots.size
        var moved = slots.isEmpty() || changes.any { it.everything }
        if (moved) {
            slots.clear()
            repeat(view.rows.size) { slots += Slot(null, null) }
        } else {
            for (change in changes) {
                mark(change)
                if (change.moved.isNotEmpty()) moved = true
            }
        }
        // A source that said too little is not believed over the rows themselves.
        while (slots.size > view.rows.size) slots.removeAt(slots.size - 1)
        while (slots.size < view.rows.size) slots += Slot(null, null)
        return moved || slots.size != size
    }

    private fun regroup(view: ThreadView, most: Int) {
        owners = IntArray(slots.size) { -1 }
        drafts = Grouping.drafts(Grouping.chosen(slots.map { it.piece ?: Piece.Hidden }, ThreadChoices.tools), owners, activeRun(view)?.id)
        val first = if (entries.isEmpty()) Grouping.firstWithin(drafts, drafts.size, most) else 0
        entries = make(EntryMaker(entries, zone, seed, day!!), view, drafts, first, drafts.size)
        rest = if (first > 0) Rest(view, drafts, first, seed) else null
    }

    /** New versions of rows that stay in the entries they are in: only those are made again, and the last, which the run changes. */
    private fun applyInPlace(view: ThreadView, before: List<Piece?>): Boolean {
        // What is left out can come back by what it becomes.
        if (entries.size != drafts.size || changed.size > MANY || ThreadChoices.tools != ToolVisibility.All) return false
        val active = activeRun(view)?.id
        // The completion notices of a run stand in its work only while it goes on.
        if (active != wasActive && slots.any { s -> (s.piece as? Piece.Note)?.let { it.step != null && (it.runId == active || it.runId == wasActive) } == true }) return false
        val next = if (changed.isEmpty()) drafts else ArrayList(drafts)
        for (i in changed) {
            val old = before[i]
            val new = slots[i].piece!!
            if (old == null || !Grouping.staysWith(old, new)) return false
            val owner = owners[i]
            if (owner >= 0) (next as ArrayList)[owner] = next[owner].with(old, new)
        }
        drafts = next
        val maker = EntryMaker(entries, zone, today = day!!)
        val out = ArrayList(entries)
        val again = changed.mapTo(LinkedHashSet()) { owners[it] }
        again += drafts.lastIndex
        // A run that settles shows the footer of its last reply, wherever that stands.
        if (active != wasActive && wasActive != null) again += drafts.indexOfLast { it.kind == EntryKind.Prose && it.runId == wasActive }
        for (d in again) {
            if (d >= 0) out[d] = maker.entry(entries[d], drafts[d], drafts.getOrNull(d - 1), drafts.getOrNull(d + 1), active, Grouping.lastOfRun(drafts, d))
        }
        entries = out
        wasActive = active
        return true
    }

    /** Makes older entries with about [most] characters. The whole thread when that were the last ones, else null. */
    fun more(most: Int): Rendered? {
        val r = rest ?: return null
        val first = Grouping.firstWithin(r.drafts, r.first, most)
        entries = make(EntryMaker(emptyList(), zone, r.seed, day!!), r.view, r.drafts, first, r.first) + entries
        rest = if (first > 0) Rest(r.view, r.drafts, first, r.seed) else null
        return if (first > 0) null else rendered(r.view, r.drafts)
    }

    private fun make(maker: EntryMaker, view: ThreadView, drafts: List<Draft>, from: Int, to: Int): List<Entry> {
        val active = activeRun(view)?.id
        wasActive = active
        return (from until to).map { maker.entry(drafts[it], drafts.getOrNull(it - 1), drafts.getOrNull(it + 1), active, Grouping.lastOfRun(drafts, it)) }
    }

    private fun activeRun(view: ThreadView): Run? = view.runs.lastOrNull { isGoingOn(it) }

    private fun mark(change: ViewChange) {
        for (m in change.moved) {
            val at = m.at.coerceIn(0, slots.size)
            slots.subList(at, (at + m.removed).coerceAtMost(slots.size)).clear()
            slots.addAll(at, List(m.inserted) { Slot(null, null) })
        }
        for (at in change.replaced) if (at in slots.indices) slots[at] = Slot(null, slots[at].piece)
    }

    private fun fill(view: ThreadView, requests: Boolean, agents: Boolean) {
        val records by lazy(LazyThreadSafetyMode.NONE) { view.requests.associateBy { it.id } }
        val helpers by lazy(LazyThreadSafetyMode.NONE) { view.subagents.associateBy { it.id } }
        val idle by lazy(LazyThreadSafetyMode.NONE) { idleCompactions(view.rows) }
        val opening by lazy(LazyThreadSafetyMode.NONE) { if (view.isProviderSubagent) view.rows.firstOrNull { it.item is UserMessageItem }?.item?.id else null }
        val pieces = Pieces({ records[it] }, { helpers[it] }, { run -> helpers.values.filter { it.origin == "app_owned" && it.runId == run } }, { run -> run?.let { idle[it] } }, { it == opening }, { view.runs })
        changed.clear()
        for (i in slots.indices) {
            val row = view.rows[i]
            val slot = slots[i]
            if (slot.row === row && !(requests && pieces.readsRequests(row)) && !(agents && pieces.readsAgents(row))) continue
            val hides = captainSince?.let { !CaptainChat.shows(row.item, it, view.runs) } == true
            slots[i] = Slot(row, if (hides) Piece.Hidden else pieces.of(row))
            changed += i
            made++
        }
    }

    /** Runs T3 Code compacted on its own, and why: `threadFeedCompactionLabels` reads them from the run's `/compact`. */
    private fun idleCompactions(rows: List<TimelineRow>): Map<String, String> {
        val out = HashMap<String, String>()
        for (row in rows) {
            val item = row.item as? UserMessageItem ?: continue
            val run = item.runId ?: continue
            UserSays.idleCompactionOf(item)?.let { out[run] = it }
        }
        return out
    }

    private fun rendered(view: ThreadView, drafts: List<Draft>): Rendered {
        val active = activeRun(view)
        val run = active?.let { runNow(it, drafts, view.starting, view.requests.any { r -> r.status == RequestStatus.Pending }) }
        val since = captainSince
        val list = when {
            !folds -> entries
            since == null -> folding.of(entries, view.runs, active?.id, run?.since ?: 0)
            // The work of a captain is not there to fold, and what it does is said below ([CaptainChat.line]).
            else -> folding.of(entries, view.runs.filter { (millis(it.requestedAt) ?: 0) < since })
        }
        return Rendered(
            RenderList(list), view.phase, if (since == null) run else run?.copy(live = null), queue(view), view.earlier, view.error,
            entries.lastOrNull { it.source?.prose?.isGrowing == true }?.key, WorkspaceRevision.of(view.rows),
        )
    }

    private fun isGoingOn(run: Run) = when (run.status) {
        RunStatus.Preparing, RunStatus.Starting, RunStatus.Running, RunStatus.Waiting -> true
        else -> false
    }

    /** `curStep` of the prototype. */
    private fun runNow(run: Run, drafts: List<Draft>, starting: String?, asks: Boolean): RunNow {
        val last = drafts.lastOrNull()
        val since = millis(run.workStartedAt) ?: millis(run.startedAt) ?: millis(run.requestedAt) ?: 0
        val prose = last?.pieces?.lastOrNull() as? Piece.Prose
        val line = when {
            prose != null && prose.item.streaming -> StepLine("Writing the reply")
            // T3 names the provider's start-up step until its first output (threadExecution.ts providerStartingPhase).
            starting != null -> StepLine(starting)
            last?.kind == EntryKind.Work -> Grouping.current(last.steps)
            ThreadChoices.tools != ToolVisibility.All -> (slots.lastOrNull { it.piece != null && it.piece !is Piece.Hidden }?.piece as? Piece.Work)?.let { Grouping.current(listOf(it.step)) } ?: StepLine("Working")
            else -> StepLine("Starting")
        }
        return RunNow(since, line, live(run, drafts, starting, asks))
    }

    /**
     * T3's thinking row (`deriveThreadFeedPresentation`): one live line at the end, whatever it is made of. Unlike T3's it is
     * there while a reply is written too, since it also says how long the run has worked. A work group says it itself, and a run
     * that [asks] the user something does not think: its card stands above the composer.
     */
    private fun live(run: Run, drafts: List<Draft>, starting: String?, asks: Boolean): LiveRow? {
        if (asks || run.status == RunStatus.Waiting) return null
        if (starting != null) return LiveRow(starting)
        val last = drafts.lastOrNull()
        if (last != null && last.runId == run.id) when (val piece = if (last.kind == EntryKind.Work) last.pieces.first() else last.pieces.last()) {
            is Piece.Work -> return null
            is Piece.Prose -> if (piece.item.streaming) return LiveRow("Writing")
            is Piece.Note -> if (piece.asksCompaction || piece.compaction?.let { isActive(it.status) } == true) return null
            else -> Unit
        }
        val agents = LiveWords.agentsAtTail(drafts, run.id)
        if (agents == 0) return LiveRow("Thinking")
        // They stand there and say so themselves.
        return if (last?.kind == EntryKind.Agent && last.pieces.count { (it as? Piece.Agent)?.card?.tone == AgentTone.Working } == agents) null else LiveRow(LiveWords.waiting(agents))
    }

    /**
     * The user's own queued messages, as T3's `getUserQueuedThreadRuns` and `deriveThreadQueueWorkflowState` (threadWorkflows.ts at
     * 2fe9f932, MIT): a subagent's or delegate's completion wake-up is not one; by `queuePosition ?? ordinal`, then ordinal; a guest's
     * message shows the guest's own words.
     */
    private fun queue(view: ThreadView): List<Queued> {
        val waiting = view.runs.filter { it.status == RunStatus.Queued }
        if (waiting.isEmpty()) return emptyList()
        val texts = view.messages.associateBy { it.id }
        val ordered = waiting.sortedWith(compareBy<Run>({ it.queuePosition?.toLong() ?: it.ordinal }, { it.ordinal }))
        return ordered.mapNotNull { run ->
            val id = run.userMessageId ?: return@mapNotNull null
            val message = texts[id]
            if (message != null && (message.delegatedCompletion != null || message.notification != null)) return@mapNotNull null
            val text = message?.context?.let { raw -> runCatching { raw.parse().guestText() }.getOrNull() } ?: message?.text.orEmpty()
            Queued(id, oneLine(AssistantQuotes.plain(text)), text, marksOf(id, message?.attachments.orEmpty()))
        }
    }

    private fun kotlinx.serialization.json.JsonElement.guestText(): String? =
        ((this as? kotlinx.serialization.json.JsonObject)?.get("guest") as? kotlinx.serialization.json.JsonObject)?.get("text")
            ?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { p -> p.isString }?.content }

    private companion object {
        /** With more new versions than this at once, grouping anew costs less. */
        const val MANY = 16
    }
}

/** Neighbouring pieces that will be one entry. */
internal class Draft(val key: String, val kind: EntryKind, val pieces: List<Piece>, val runId: String?) {
    fun with(old: Piece, new: Piece) = Draft(key, kind, pieces.map { if (it === old) new else it }, runId)

    val steps: List<Step> get() = pieces.mapNotNull { (it as? Piece.Work)?.step ?: (it as? Piece.Note)?.step }
}

internal object Grouping {
    /** Whether no later reply of the same run comes before the user speaks again. */
    fun lastOfRun(drafts: List<Draft>, at: Int): Boolean {
        val run = drafts[at].runId ?: return true
        for (j in at + 1 until drafts.size) {
            val d = drafts[j]
            if (d.kind == EntryKind.User) return true
            if (d.kind == EntryKind.Prose && d.runId == run && (d.pieces.first() as? Piece.Prose)?.item?.delivery != EntryMaker.ASYNC) return false
        }
        return true
    }

    /** Without what the user does not want to see. */
    fun chosen(pieces: List<Piece>, tools: ToolVisibility): List<Piece> {
        if (tools == ToolVisibility.All) return pieces
        val last = HashMap<String?, Piece>()
        if (tools == ToolVisibility.Answers) for (p in pieces) if (p is Piece.Prose) last[p.item.runId] = p
        return pieces.map { p ->
            when {
                p is Piece.Work -> if (tools == ToolVisibility.Failed && p.step.end.bad) p else Piece.Hidden
                p is Piece.Agent -> if (tools == ToolVisibility.Failed && p.card.tone == AgentTone.Failed) p else Piece.Hidden
                p is Piece.Prose && tools == ToolVisibility.Answers -> if (p.item.runId == null || last[p.item.runId] === p) p else Piece.Hidden
                else -> p
            }
        }
    }

    /** [owners] gets the place of the draft that each piece is in. [active]: the run that goes on, whose notices of completed commands join its work. */
    fun drafts(pieces: List<Piece>, owners: IntArray, active: String? = null): List<Draft> {
        val out = ArrayList<Draft>()
        val names = HashSet<String>()
        var i = 0
        while (i < pieces.size) {
            val piece = pieces[i]
            if (piece is Piece.Hidden) {
                i++
                continue
            }
            val end = when (piece) {
                is Piece.Work -> workEnd(pieces, i, active)
                is Piece.Agent -> agentsEnd(pieces, i)
                else -> i + 1
            }
            val mine = if (end > i + 1) pieces.subList(i, end).filter { it !is Piece.Hidden } else listOf(piece)
            for (k in i until end) if (pieces[k] !is Piece.Hidden) owners[k] = out.size
            out += draft(piece, mine, names)
            i = end
        }
        return out
    }

    /** Whether [new] goes where [old] was, under the same name, and parts nothing that was together. */
    fun staysWith(old: Piece, new: Piece): Boolean = when {
        old is Piece.Hidden || new is Piece.Hidden -> old === new
        old is Piece.Work && new is Piece.Work -> old.step.id == new.step.id && old.step.item.runId == new.step.item.runId
        old is Piece.User && new is Piece.User -> old.item.messageId == new.item.messageId && old.item.runId == new.item.runId
        old is Piece.Prose && new is Piece.Prose -> old.item.messageId == new.item.messageId && old.item.runId == new.item.runId
        old is Piece.Plan && new is Piece.Plan -> old.item.id == new.item.id
        old is Piece.Note && new is Piece.Note -> old.id == new.id && (old.step == null) == (new.step == null)
        else -> false
    }

    /** T3 folds the helpers one turn started one after another into one row of them. */
    private fun agentsEnd(pieces: List<Piece>, start: Int): Int {
        val run = (pieces[start] as Piece.Agent).runId ?: return start + 1
        var end = start + 1
        var i = end
        while (i < pieces.size) {
            val p = pieces[i++]
            if (p is Piece.Hidden) continue
            if (p !is Piece.Agent || p.runId != run) break
            end = i
        }
        return end
    }

    /** Work of one run, up to the next thing that is none. What has no place of its own does not part it. */
    private fun workEnd(pieces: List<Piece>, start: Int, active: String?): Int {
        val run = (pieces[start] as Piece.Work).step.item.runId
        var end = start + 1
        var i = end
        while (i < pieces.size) {
            val p = pieces[i++]
            if (p is Piece.Hidden) continue
            if (p is Piece.Note && p.step != null && p.runId == run && run == active && run != null) {
                end = i
                continue
            }
            if (p !is Piece.Work || p.step.item.runId != run) break
            end = i
        }
        return end
    }

    private fun draft(piece: Piece, all: List<Piece>, names: HashSet<String>): Draft = when (piece) {
        is Piece.User -> Draft(name("m:${piece.item.messageId}", names), EntryKind.User, all, piece.item.runId)
        is Piece.Prose -> Draft(name("m:${piece.item.messageId}", names), EntryKind.Prose, all, piece.item.runId)
        is Piece.Plan -> Draft(name("p:${piece.item.id}", names), EntryKind.Plan, all, piece.item.runId)
        is Piece.Work -> Draft(name("w:${piece.step.id}", names), EntryKind.Work, all, piece.step.item.runId)
        is Piece.Note -> Draft(name("n:${piece.id}", names), EntryKind.Note, all, piece.runId)
        is Piece.Answers -> Draft(name("a:${piece.id}", names), EntryKind.Answers, all, null)
        is Piece.Shown -> Draft(name("h:${piece.id}", names), EntryKind.Shown, all, piece.runId)
        is Piece.Sent -> Draft(name("s:${piece.id}", names), EntryKind.Sent, all, piece.runId)
        is Piece.Agent -> Draft(name("g:${piece.id}", names), EntryKind.Agent, all, piece.runId)
        is Piece.Unsupported -> Draft(name("u:${piece.id}", names), EntryKind.Unsupported, all, null)
        Piece.Hidden -> error("nothing to show")
    }

    /** Two entries of one name would stop the list. The same id can come twice, from another thread for instance. */
    private fun name(wish: String, names: HashSet<String>): String {
        if (names.add(wish)) return wish
        var n = 2
        while (!names.add("$wish#$n")) n++
        return "$wish#$n"
    }

    /** The first of the drafts before [end] that have [most] characters between them; at least one of them. */
    fun firstWithin(drafts: List<Draft>, end: Int, most: Int): Int {
        if (most == Int.MAX_VALUE) return 0
        var left = most
        var first = end
        while (first > 0 && left > 0) left -= maxOf(LEAST, sizeOf(drafts[--first]))
        return first
    }

    /** What has to be parsed, in characters. */
    private fun sizeOf(draft: Draft): Int = when (val piece = draft.pieces.first()) {
        is Piece.User -> piece.item.text.length
        is Piece.Prose -> piece.item.text.length
        is Piece.Plan -> piece.item.markdown.length
        else -> 0
    }

    /** An entry without text is not free either. */
    private const val LEAST = 200

    fun current(steps: List<Step>): StepLine = LiveWords.latest(steps)?.let(LiveWords::of) ?: StepLine("Starting")
}
