package dev.terncode.feature.thread.model

import dev.terncode.feature.thread.view.Outgoing
import dev.terncode.feature.thread.view.SendMark
import dev.terncode.feature.thread.view.SendTone
import dev.terncode.protocol.model.ItemStatus
import java.time.ZoneId

/**
 * What the phone itself adds to a thread: opened work, the messages that are on their way and what became of them.
 * Makes the list that is drawn from the one that was rendered; entries nothing was added to stay the same objects.
 * Main thread.
 */
internal class Shown {
    /** Ids of the first steps of open groups, and of open steps. */
    private val openGroups = HashSet<String>()
    private val openSteps = HashSet<String>()

    /** Keys of open folds of runs, and of the user's long messages shown whole. */
    private val openFolds = HashSet<String>()
    private val openWhole = HashSet<String>()

    /** `<details>` folds turned the other way than their message made them, by the key of their entry. */
    private val details = HashMap<String, MutableSet<BlockKey>>()
    private val detailed = HashMap<String, Pair<Entry, Entry>>()
    private val folds = HashMap<String, Pair<Entry, Entry>>()
    private val wholes = HashMap<String, Pair<Entry, Entry>>()
    private var outgoing: List<Outgoing> = emptyList()
    private val made = HashMap<String, Opened>()
    /** With the gap above them: after a start they are there before the thread is. */
    private val bubbles = HashMap<String, Pair<Float, Entry>>()
    private val lines = HashMap<String, Entry>()

    /** Raised by every tap that opens or closes something. */
    private var round = 0

    private class Opened(val of: Entry, val round: Int, val entry: Entry)

    fun isOpen(group: Entry): Boolean = group.steps.any { it.id in openGroups }

    /** Returns whether it is open now. */
    fun toggleGroup(group: Entry): Boolean {
        round++
        if (isOpen(group)) {
            made.remove(group.key)
            group.steps.forEach { openGroups -= it.id }
            return false
        }
        openGroups += group.steps.first().id
        return true
    }

    /** Returns whether it is open now. */
    fun toggleFold(key: String): Boolean = toggle(openFolds, key)

    fun isFoldOpen(key: String): Boolean = key in openFolds

    fun toggleWhole(key: String): Boolean = toggle(openWhole, key)

    /** A `<details>` fold in a message: opened if it was closed, closed if it was open. */
    fun toggleDetails(key: BlockKey) {
        round++
        val keys = details.getOrPut(key.entry) { HashSet() }
        if (!keys.remove(key)) keys += key
        if (keys.isEmpty()) details -= key.entry
        detailed -= key.entry
    }

    private fun toggle(set: MutableSet<String>, key: String): Boolean {
        round++
        if (set.remove(key)) return false
        set += key
        return true
    }

    /** The entry of [key] as the thread made it, also one that a fold hides. */
    fun sourceOf(list: RenderList, key: String): Entry? {
        for (e in list.entries) {
            if (e.key == key) return e
            e.inner.firstOrNull { it.key == key }?.let { return it }
        }
        return null
    }

    fun toggleStep(id: String): Boolean {
        round++
        if (openSteps.remove(id)) return false
        openSteps += id
        return true
    }

    /** When each was first here, and those that the machine has while the thread does not show them yet, with the time they left. */
    private val since = HashMap<String, Long>()
    private val delivered = LinkedHashMap<String, Pair<Outgoing, Long>>()

    /** [at]: now, in ms since the epoch. */
    fun setOutgoing(now: List<Outgoing>, at: Long = System.currentTimeMillis()) {
        val ids = now.mapTo(HashSet()) { it.id }
        // What went out well is never away, not even for the moment between the outbox and the thread.
        for (o in outgoing) if (o.id !in ids && isQuiet(o)) delivered[o.id] = o to at
        for (o in now) {
            delivered -= o.id
            since.getOrPut(o.id) { at }
        }
        outgoing = now
        forget()
    }

    /** The thread has [queued] above the composer, and nothing more to say about what left before [before]. Returns whether that changes the list. */
    fun settle(queued: Set<String>, before: Long): Boolean {
        val had = delivered.size
        delivered.entries.removeAll { (id, left) -> id in queued || left.second < before }
        if (delivered.size != had) forget()
        return delivered.size != had
    }

    private fun forget() {
        val ids = outgoing.mapTo(HashSet()) { it.id } + delivered.keys
        since.keys.retainAll(ids)
        bubbles.keys.retainAll(ids)
        bares.keys.retainAll(ids.mapTo(HashSet()) { "m:$it" })
        lines.keys.retainAll(ids)
    }

    private fun isQuiet(o: Outgoing) = o.line?.mark != SendMark.Failed && (o.line?.tone ?: SendTone.Quiet) == SendTone.Quiet

    /** Above the composer, and not in the thread. */
    private fun waitsAbove(o: Outgoing) = o.queues && isQuiet(o) && !o.isUploading

    /** Messages of ours that wait for the run to end, before the thread says so. */
    var queueing: List<Outgoing> = emptyList()
        private set

    /** Whether the entry [key] is a message from here: it came with the tap, not from the machine. */
    fun isOwn(key: String): Boolean = key.startsWith("m:") && key.substring(2) in since

    /** A message of ours went and the thread does not show it yet: T3 shows "Thinking" from the tap on. Not while it cannot go. */
    var isSending = false
        private set

    /** The run that a usage limit ended, while a card says so: its own notices of that are left out. */
    private var limited: String? = null

    /** Returns whether that is new. */
    fun setLimited(run: String?): Boolean = (run != limited).also { limited = run }

    private fun repeatsLimit(e: Entry): Boolean {
        if (e.kind != EntryKind.Note || e.runId != limited) return false
        val item = (e.source?.pieces?.singleOrNull() as? Piece.Note)?.error ?: return false
        return item.status == ItemStatus.Failed && item.failure.kind == "usage_limit"
    }

    /** What works now is behind the line of the turn that goes on. */
    var hidesWork = false
        private set

    /** What work is doing that stands above a message of ours: the live line is the last of the thread, below that message. */
    var workAbove: StepLine? = null
        private set
    private val overtaken = HashMap<String, Pair<Entry, Entry>>()

    /** [e], with the line of work that is over. */
    private fun overtaken(e: Entry): Entry {
        val head = e.blocks.firstOrNull() as? WorkBlock ?: return e
        workAbove = head.work.running ?: return e
        overtaken[e.key]?.let { (of, made) -> if (of === e) return made }
        val work = EntryMaker.summary(e.steps, null)
        val made = Entry(e.key, e.kind, listOf(WorkBlock(head.key, head.top, work, head.open)) + e.blocks.drop(1), e.text, e.steps, e.source, e.runId, e.inner)
        overtaken.clear()
        overtaken[e.key] = e to made
        return made
    }

    /** T3 `deriveThreadFeedPresentation`: while a turn with agents goes on, its agents stand for its work, until its line is tapped. */
    private fun quietRun(list: RenderList): String? {
        for (i in list.entries.indices.reversed()) {
            val e = list.entries[i]
            if (e.kind == EntryKind.Fold && isLive(e)) return e.runId.takeIf { e.key !in openFolds }
        }
        return null
    }

    private fun isLive(fold: Entry) = (fold.blocks.first() as FoldBlock).let { it.live && it.agents != null }

    fun of(list: RenderList, now: Long = System.currentTimeMillis()): RenderList {
        isSending = false
        hidesWork = false
        workAbove = null
        queueing = emptyList()
        val quiet = quietRun(list)
        if (quiet == null && limited == null && outgoing.isEmpty() && delivered.isEmpty() && openGroups.isEmpty() && openFolds.isEmpty() && openWhole.isEmpty() && details.isEmpty()) return list
        val out = ArrayList<Entry>(list.entries.size + outgoing.size * 2)
        val waiting = LinkedHashMap<String, Outgoing>()
        for ((o, _) in delivered.values) waiting["m:${o.id}"] = o
        for (o in outgoing) waiting["m:${o.id}"] = o
        val there = if (waiting.isEmpty()) emptySet() else list.entries.mapTo(HashSet()) { it.key }
        val isOvertaken = waiting.any { (key, o) -> key !in there && !waitsAbove(o) }
        // The entries of open folds. Runs can overlap, so an entry may be behind two of them: it is in the list once.
        val inside = HashSet<String>()
        for (e in list.entries) {
            if (e.key in inside || limited != null && repeatsLimit(e)) continue
            if (quiet != null && e.kind == EntryKind.Work && e.runId == quiet && e.steps.none { it.end.bad }) {
                hidesWork = e === list.entries.last()
                continue
            }
            if (e.kind == EntryKind.Fold && e.key in openFolds && isLive(e)) {
                out += unfolded(e)
                continue
            }
            if (e.kind == EntryKind.Fold && e.key in openFolds && e.inner.isNotEmpty()) {
                out += unfolded(e)
                for (x in e.inner) if (inside.add(x.key)) out += shownOf(x)
                continue
            }
            out += shownOf(if (isOvertaken) overtaken(e) else e)
            val o = waiting.remove(e.key) ?: continue
            delivered -= o.id
            val line = line(o, now) ?: continue
            // Its line says what became of it; the time and copy come in its place when it goes.
            out[out.lastIndex] = bare(out.last())
            out += line
        }
        for (o in waiting.values) {
            if (waitsAbove(o)) {
                queueing = queueing + o
                continue
            }
            if (isQuiet(o) && !o.isUploading) isSending = true
            val line = line(o, now)
            val bubble = bubble(o, out.lastOrNull()?.kind)
            out += if (line == null) bubble else bare(bubble)
            if (line != null) out += line
        }
        return RenderList(out)
    }

    private fun shownOf(e: Entry): Entry = when {
        e.kind == EntryKind.Work -> opened(e)
        e.kind == EntryKind.User && e.key in openWhole -> folded(whole(e))
        else -> folded(e)
    }

    private fun folded(e: Entry): Entry {
        val keys = details[e.key] ?: return e
        detailed[e.key]?.let { (of, made) -> if (of === e) return made }
        val made = Entry(e.key, e.kind, Details.apply(e.blocks, keys), e.text, e.steps, e.source, e.runId, e.inner)
        detailed[e.key] = e to made
        return made
    }

    private val bares = HashMap<String, Pair<Entry, Entry>>()

    private fun bare(e: Entry): Entry {
        if (e.blocks.none { it is ActsBlock }) return e
        bares[e.key]?.let { (of, made) -> if (of === e) return made }
        val made = Entry(e.key, e.kind, e.blocks.filter { it !is ActsBlock }, e.text, e.steps, e.source, e.runId)
        bares[e.key] = e to made
        return made
    }

    private fun unfolded(e: Entry): Entry {
        folds[e.key]?.let { (of, made) -> if (of === e) return made }
        val head = e.blocks.first() as FoldBlock
        val made = Entry(e.key, e.kind, listOf(FoldBlock(head.key, head.top, head.label, head.work, open = true, since = head.since, agents = head.agents)), runId = e.runId, inner = e.inner)
        folds[e.key] = e to made
        return made
    }

    /** All of a long message, made here: it is opened seldom, and a message is short to parse. */
    private fun whole(e: Entry): Entry {
        wholes[e.key]?.let { (of, made) -> if (of === e) return made }
        val piece = e.source?.pieces?.firstOrNull() as? Piece.User
        val sender = e.blocks.firstNotNullOfOrNull { it as? SenderBlock }
        // Behind its line a message of another agent does not show its files either.
        val files = if (sender != null && piece != null) marksOf(piece.item.messageId, piece.item.attachments) else e.blocks.firstNotNullOfOrNull { it as? AttachmentsBlock }?.files.orEmpty()
        val card = if (piece != null) UserCard.blocks(e.key, piece.says, files, piece.dividers, open = true)
        else Prose.user(e.key, e.text?.text ?: return e, files, open = true, head = sender?.opened())
        val first = card[0].placed(top = e.blocks[0].top)
        val under = if (sender != null && piece != null) listOfNotNull(UserCard.acts(e.key, piece, e.source?.around?.time.orEmpty(), open = true))
        else e.blocks.filter { it.card == CardPart.None && it !is NoteBlock }
        val made = Entry(e.key, e.kind, listOf(first) + card.drop(1) + under, e.text, e.steps, e.source, e.runId)
        wholes[e.key] = e to made
        return made
    }

    private fun opened(e: Entry): Entry {
        if (!isOpen(e)) return e
        val before = made[e.key]
        if (before != null && before.of === e && before.round == round) return before.entry
        val head = e.blocks.first() as WorkBlock
        val blocks = ArrayList<RBlock>(e.steps.size + 2)
        val alone = FileVerbs.direct(e.steps)
        blocks += WorkBlock(head.key, head.top, head.work, open = true)
        val old = before?.entry?.blocks?.associateBy { it.key }
        // As in T3, the line of a step that is alone opens what is behind the step.
        if (alone != null) blocks += DetailBlock(BlockKey("s:${e.key}:${alone.id}", BlockKey.DETAIL), alone, CardPart.of(0, 1))
        else for ((i, step) in e.steps.withIndex()) steps(blocks, e, i, step)
        blocks += e.blocks.filterIsInstance<ViewedBlock>()
        for (i in blocks.indices) old?.get(blocks[i].key)?.let { if (it.looksLike(blocks[i])) blocks[i] = it }
        return Entry(e.key, e.kind, blocks, e.text, e.steps, e.source, e.runId).also { made[e.key] = Opened(e, round, it) }
    }

    private fun steps(blocks: MutableList<RBlock>, e: Entry, i: Int, step: Step) {
        val open = step.id in openSteps
        val place = CardPart.of(i, e.steps.size)
        blocks += StepBlock(BlockKey("s:${e.key}:${step.id}", BlockKey.HEAD), step, place, open)
        if (open) blocks += DetailBlock(BlockKey("s:${e.key}:${step.id}", BlockKey.DETAIL), step, place)
    }

    /** The same blocks under the same keys as the thread's own entry will have: nothing moves when that arrives. */
    private fun bubble(o: Outgoing, previous: EntryKind?): Entry {
        val key = "m:${o.id}"
        val above = EntryGaps.above(previous, EntryKind.User)
        bubbles[o.id]?.let { (gap, made) -> if (gap == above && made.text?.text == o.text) return made }
        // With its time and copy from the start: the thread's own entry has them too.
        val acts = ActsBlock(BlockKey(key, BlockKey.ACTS), 0f, o.id, clock(since[o.id] ?: System.currentTimeMillis(), ZoneId.systemDefault()), user = true)
        val blocks = Prose.user(key, o.text, o.attachments).mapIndexed { i, b -> if (i == 0) b.placed(top = b.top + above) else b } + acts
        return Entry(key, EntryKind.User, blocks, EntryText(o.id, o.text, isUser = true)).also { bubbles[o.id] = above to it }
    }

    /** What went well needs no words: "Sending" is said only when it takes long, and that it was sent is seen by what follows. */
    private fun line(o: Outgoing, now: Long): Entry? {
        if (o.line == null) return null
        if (isQuiet(o) && !o.isUploading && (o.line.mark == SendMark.Sent || now - (since[o.id] ?: now) < SLOW_MILLIS)) return null
        lines[o.id]?.let { if ((it.blocks[0] as StatusBlock).message == o) return it }
        val key = "o:${o.id}"
        return Entry(key, EntryKind.Status, listOf(StatusBlock(BlockKey(key, BlockKey.STATUS), 0f, o))).also { lines[o.id] = it }
    }

    companion object {
        /** A message that is not gone after this says that it is being sent. */
        const val SLOW_MILLIS = 2_500L
    }
}
