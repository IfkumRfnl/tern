package dev.terncode.feature.thread.model

import dev.terncode.protocol.model.Run
import dev.terncode.protocol.model.RunStatus

/**
 * A run that is over folds behind one line, as in T3's feed (`deriveThreadFeedRunFolds`): its work, the notes of what went
 * on and the replies on the way. Its last reply, final answers, plans, answers, pages, sent words and the notes that stay
 * are in sight, and so are the replies T3 keeps in a fold (#47146, [FoldReplies]): the one before an answered question, the
 * one a steer answered, and an answer that a short sign-off followed. A run that goes on, that failed, or that was stopped and is the last one shows everything. A message of
 * the user in the middle of a run parts it: what follows folds on its own line, "Continued for".
 *
 * The fold stands where the first thing it hides stood; [Entry.inner] holds everything from there to the last thing it
 * hides, for [Shown] to open. Text thread only.
 */
internal class Folding {
    private var made = HashMap<String, Entry>()

    /** The folds of what was shown before anything was known: their lines are taken over where they look the same. */
    fun startFrom(list: RenderList) {
        made = list.entries.filter { it.kind == EntryKind.Fold }.associateByTo(HashMap()) { it.key }
    }

    /** [active]: the run that goes on, whose line counts from [since] in ms. */
    fun of(all: List<Entry>, runs: List<Run>, active: String? = null, since: Long = 0): List<Entry> {
        val entries = Compactions.once(all)
        if (entries.none { it.runId != null }) return entries
        byId = runs.associateBy { it.id }
        wakes = FoldWakes.of(entries, byId)
        kept = retainedReplies(entries)
        val latest = runs.maxByOrNull { it.ordinal }?.id
        val writing = HashSet<String>()
        for (e in entries) {
            val id = wakes.runOf(e) ?: continue
            if (e.kind != EntryKind.Prose) continue
            if (proseOf(e)?.item?.streaming == true) writing += id
        }
        val out = ArrayList<Entry>(entries.size)
        val next = HashMap<String, Entry>()
        var start = 0
        while (start < entries.size) {
            var end = start
            while (end < entries.size && entries[end].kind != EntryKind.User) end++
            span(entries, start, end, out, next) { id -> id !in writing && settled(byId[id], latest) }
            if (end < entries.size) out += entries[end]
            start = end + 1
        }
        if (active != null && since > 0) working(out, active, since, next)
        made = next
        return if (next.isEmpty()) entries else out
    }

    /**
     * T3's live fold, only for a run whose agents stand for its work: the line that shows that work, where its fold will
     * stand. How long a run has worked is told by the live line at the end of the list, next to what it does.
     */
    private fun working(out: MutableList<Entry>, run: String, since: Long, next: MutableMap<String, Entry>) {
        val key = "f:$run"
        if (key in next) return
        // Earlier turns can hold something of the run, a subagent it goes on with: its own prompt comes first.
        val prompt = out.indexOfFirst { it.kind == EntryKind.User && it.runId == run }
        if (prompt >= 0 && (out[prompt].source?.pieces?.firstOrNull() as? Piece.User)?.let { UserSays.isCompactCommand(it.item) } == true) return
        if (out.any { it.runId == run && (it.source?.pieces?.firstOrNull() as? Piece.Note)?.asksCompaction == true }) return
        var at = prompt + 1
        while (at < out.size && !(out[at].runId == run && begins(out[at]))) at++
        val agents = countOf(out.filter { it.runId == run }) ?: return
        if (out.none { it.kind == EntryKind.Work && it.runId == run }) return
        val block = FoldBlock(BlockKey(key, BlockKey.HEAD), EntryGaps.above(out.getOrNull(at - 1)?.kind, EntryKind.Work), "Working", WorkSummary(0, 0, 0), open = false, since = since, agents = agents)
        val old = made[key]
        val same = old?.blocks?.firstOrNull()?.takeIf { it.looksLike(block) }
        val entry = if (same != null && old.inner.isEmpty()) old else Entry(key, EntryKind.Fold, listOf(same ?: block), runId = run)
        next[key] = entry
        out.add(at, entry)
    }

    private fun begins(e: Entry): Boolean = when (e.kind) {
        EntryKind.Prose, EntryKind.Work, EntryKind.Agent -> true
        EntryKind.Note -> (e.source?.pieces?.firstOrNull() as? Piece.Note)?.folds == true
        else -> false
    }

    private fun countOf(entries: List<Entry>): AgentCount? {
        val cards = entries.filter { it.kind == EntryKind.Agent }.flatMap { it.agents }
        return if (cards.isEmpty()) null else AgentCount(cards.count { it.tone == AgentTone.Working }, cards.size)
    }

    /** Between two messages of the user. A run that is not [foldable] keeps all of it. */
    private fun span(
        entries: List<Entry>, start: Int, end: Int, out: MutableList<Entry>, next: MutableMap<String, Entry>,
        foldable: (String) -> Boolean,
    ) {
        val prompt = entries.getOrNull(start - 1)
        val anchors = HashMap<Int, Fold>()
        val hidden = BooleanArray(end - start)
        val runs = LinkedHashSet<String>()
        for (i in start until end) wakes.runOf(entries[i])?.let(runs::add)
        for (id in runs) {
            if (!foldable(id)) continue
            val terminal = lastProse(entries, id)
            val compaction = entries.lastOrNull { wakes.runOf(it) == id && Compactions.isOne(it) }?.key
            var from = -1
            var to = -1
            var works = false
            for (i in start until end) {
                val e = entries[i]
                if (wakes.runOf(e) != id || !hides(e, terminal, compaction)) continue
                hidden[i - start] = true
                if (from < 0) from = i
                to = i
                if (e.kind == EntryKind.Work || e.kind == EntryKind.Prose || e.kind == EntryKind.Agent) works = true
            }
            if (!works) {
                for (i in start until end) if (wakes.runOf(entries[i]) == id) hidden[i - start] = false
                continue
            }
            // A run that has folded above already goes on here, even past a message that is not its steer: one first fold a run.
            anchors[from] = Fold(id, !isSteer(prompt, id) && "f:$id" !in next, from, to)
        }
        for (i in start until end) {
            anchors[i]?.let { fold ->
                val inner = entries.subList(fold.from, fold.to + 1).toList()
                val mine = inner.filter { wakes.runOf(it) == fold.runId }
                out += foldEntry(fold, inner, mine, prompt, out.lastOrNull()?.kind, entries).also { next[it.key] = it }
            }
            if (!hidden[i - start]) out += entries[i]
        }
    }

    /** A message of the user in a run that it did not start: what follows it goes on. */
    private fun isSteer(prompt: Entry?, id: String): Boolean {
        if (prompt?.runId != id) return false
        val opener = byId[id]?.userMessageId ?: return false
        return prompt.text?.messageId != opener
    }

    /**
     * T3's `deriveFeedFoldRetainedAssistantIds`: each run's replies, work and steers in order, also across the messages that
     * steer it. An answered question has no run of its own here: it is of the run it stands in.
     */
    private fun retainedReplies(entries: List<Entry>): Set<String> {
        val byRun = LinkedHashMap<String, MutableList<FoldReply>>()
        var current: String? = null
        val woken = HashSet<String>()
        for (e in entries) {
            if (e.kind == EntryKind.User) {
                val replies = e.runId?.let(byRun::get)
                if (!replies.isNullOrEmpty() && steers(e) && replies.last() != FoldReply.Steer) replies += FoldReply.Steer
                current = e.runId
                continue
            }
            val id = wakes.runOf(e) ?: current?.takeIf { e.kind == EntryKind.Answers } ?: continue
            current = id
            if (e.runId != null && e.runId != id && woken.add(e.runId)) byRun.getOrPut(id) { ArrayList() } += FoldReply.Wake
            val replies = repliesOf(e) ?: continue
            byRun.getOrPut(id) { ArrayList() }.addAll(replies)
        }
        return byRun.values.flatMapTo(HashSet()) { FoldReplies.retained(it) }
    }

    private fun steers(e: Entry): Boolean {
        val intent = (e.source?.pieces?.firstOrNull() as? Piece.User)?.item?.inputIntent
        return intent == "steer" || intent == "promoted_queued_to_steer" || isSteer(e, e.runId.orEmpty())
    }

    private fun repliesOf(e: Entry): List<FoldReply>? = when (e.kind) {
        EntryKind.Prose -> proseOf(e)?.item?.let { listOf(FoldReply.Assistant(e.key, it.text, it.phase, it.delivery == EntryMaker.ASYNC)) }
        EntryKind.Work -> e.steps.map { FoldReplies.of(it.item) }
        EntryKind.Answers -> listOf(FoldReply.QuestionAnswer)
        EntryKind.Note -> listOf(if ((e.source?.pieces?.firstOrNull() as? Piece.Note)?.mark in PAUSES) FoldReply.InteractivePause else FoldReply.Work())
        EntryKind.Agent, EntryKind.Shown, EntryKind.Sent -> listOf(FoldReply.Work())
        else -> null
    }

    private var kept: Set<String> = emptySet()

    private class Fold(val runId: String, val first: Boolean, val from: Int, val to: Int)

    private var byId: Map<String, Run> = emptyMap()
    private var wakes = FoldWakes.NONE

    private fun foldEntry(fold: Fold, inner: List<Entry>, mine: List<Entry>, prompt: Entry?, previous: EntryKind?, entries: List<Entry>): Entry {
        // Of its run, and of the message that parted it: the same while older entries come in above.
        val key = if (fold.first) "f:${fold.runId}" else "f:${fold.runId}:${prompt?.key}"
        val run = byId[fold.runId]
        val ends = mine + listOfNotNull(entries.firstOrNull { it.key == lastProse(entries, fold.runId) })
        val ms = (if (fold.first) timeOf(fold.runId) else null) ?: spanOf(prompt, ends)
        val time = ms?.takeIf { it >= 1000 }?.let(::elapsed)
        val stopped = run?.status == RunStatus.Interrupted || run?.status == RunStatus.Cancelled
        val label = when {
            !fold.first -> time?.let { "Continued for $it" } ?: "Continued"
            stopped -> time?.let { "You stopped after $it" } ?: "You stopped this run"
            else -> time?.let { "Worked for $it" } ?: "Worked"
        }
        val steps = mine.flatMap { it.steps }
        val files = HashSet<String>()
        for (s in steps) if (s.kind == StepKind.Edit) files += s.files
        val block = FoldBlock(BlockKey(key, BlockKey.HEAD), EntryGaps.above(previous, EntryKind.Work), label, WorkSummary(steps.sumOf { it.count }, files.size, ms ?: 0), open = false, agents = countOf(entries.filter { it.kind == EntryKind.Agent && wakes.runOf(it) == fold.runId }))
        val old = made[key]
        val same = old?.blocks?.firstOrNull()?.takeIf { it.looksLike(block) }
        if (same != null && old.inner.size == inner.size && old.inner.indices.all { old.inner[it] === inner[it] }) return old
        return Entry(key, EntryKind.Fold, listOf(same ?: block), runId = fold.runId, inner = inner)
    }

    /** Whether a run is over and folds; one that is not known here is taken as over. */
    private fun settled(run: Run?, latest: String?): Boolean = when (run?.status) {
        null -> true
        RunStatus.Preparing, RunStatus.Queued, RunStatus.Starting, RunStatus.Running, RunStatus.Waiting, RunStatus.Failed -> false
        RunStatus.Interrupted, RunStatus.Cancelled -> run.id != latest
        else -> true
    }

    private fun hides(e: Entry, terminal: String?, compaction: String?): Boolean = when (e.kind) {
        EntryKind.Work -> true
        // Agents that failed or wait for somebody are never folded away.
        EntryKind.Agent -> e.agents.none { it.urgent }
        EntryKind.Prose -> e.key != terminal && proseOf(e)?.item?.phase != FINAL && e.key !in kept
        // Folded dividers lose their place in the turn, so only the latest stays in sight.
        EntryKind.Note -> (e.source?.pieces?.firstOrNull() as? Piece.Note)?.folds == true || e.key in wakes.entries || (compaction != null && Compactions.isOne(e) && e.key != compaction)
        else -> false
    }

    /** The run's own time, and that of the runs folded into it without the wait before them. */
    private fun timeOf(id: String): Long? {
        var ms = byId[id]?.let(::timeOf) ?: return null
        for (wake in wakes.of(id)) ms += byId[wake]?.let(::timeOf) ?: 0
        return ms
    }

    private fun lastProse(entries: List<Entry>, id: String): String? =
        entries.lastOrNull { wakes.runOf(it) == id && it.kind == EntryKind.Prose && proseOf(it)?.item?.delivery != EntryMaker.ASYNC }?.key

    private fun proseOf(e: Entry) = e.source?.pieces?.firstOrNull() as? Piece.Prose

    private companion object {
        const val FINAL = "final_answer"

        /** The lines of what asked the user something: T3's interactive requests. */
        val PAUSES = setOf(NoteMark.Check, NoteMark.No, NoteMark.Question, NoteMark.Lock, NoteMark.Link, NoteMark.Mail)

        fun timeOf(run: Run): Long? {
            val from = millis(run.startedAt) ?: return null
            val to = millis(run.completedAt) ?: return null
            return (to - from).takeIf { it >= 0 }
        }

        /** From the prompt, or else the first thing, to the end of the last. */
        fun spanOf(prompt: Entry?, entries: List<Entry>): Long? {
            val from = prompt?.let(::startOf) ?: entries.mapNotNull(::startOf).minOrNull() ?: return null
            val to = entries.mapNotNull(::finishOf).maxOrNull() ?: return null
            return (to - from).takeIf { it >= 0 }
        }

        fun startOf(e: Entry): Long? = when (val p = e.source?.pieces?.firstOrNull()) {
            is Piece.User -> millis(p.item.startedAt) ?: millis(p.item.updatedAt)
            is Piece.Prose -> millis(p.item.startedAt) ?: millis(p.item.updatedAt)
            is Piece.Work -> e.steps.minOfOrNull { it.startedAt }
            else -> null
        }

        fun finishOf(e: Entry): Long? = when (val p = e.source?.pieces?.firstOrNull()) {
            is Piece.Prose -> millis(p.item.completedAt) ?: millis(p.item.updatedAt)
            is Piece.Work -> e.steps.maxOfOrNull { endOf(it) }
            else -> null
        }
    }
}
