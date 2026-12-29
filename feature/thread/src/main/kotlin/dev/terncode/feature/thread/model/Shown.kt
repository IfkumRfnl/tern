package dev.terncode.feature.thread.model

import dev.terncode.feature.thread.view.Outgoing
import dev.terncode.feature.thread.view.SendMark
import dev.terncode.feature.thread.view.SendTone
import dev.terncode.protocol.model.ItemStatus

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

    fun setOutgoing(now: List<Outgoing>) {
        outgoing = now
        val ids = now.mapTo(HashSet()) { it.id }
        bubbles.keys.retainAll(ids)
        bares.keys.retainAll(now.mapTo(HashSet()) { "m:${it.id}" })
        lines.keys.retainAll(ids)
    }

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

    /** T3 `deriveThreadFeedPresentation`: while a turn with agents goes on, its agents stand for its work, until its line is tapped. */
    private fun quietRun(list: RenderList): String? {
        for (i in list.entries.indices.reversed()) {
            val e = list.entries[i]
            if (e.kind == EntryKind.Fold && isLive(e)) return e.runId.takeIf { e.key !in openFolds }
        }
        return null
    }

    private fun isLive(fold: Entry) = (fold.blocks.first() as FoldBlock).let { it.live && it.agents != null }

    fun of(list: RenderList): RenderList {
        isSending = false
        hidesWork = false
        val quiet = quietRun(list)
        if (quiet == null && limited == null && outgoing.isEmpty() && openGroups.isEmpty() && openFolds.isEmpty() && openWhole.isEmpty() && details.isEmpty()) return list
        val out = ArrayList<Entry>(list.entries.size + outgoing.size * 2)
        val waiting = LinkedHashMap<String, Outgoing>()
        for (o in outgoing) waiting["m:${o.id}"] = o
        var inside: Set<String> = emptySet()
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
                for (x in e.inner) out += shownOf(x)
                inside = e.inner.mapTo(HashSet()) { it.key }
                continue
            }
            out += shownOf(e)
            val o = waiting.remove(e.key) ?: continue
            val line = line(o) ?: continue
            // Its line says what became of it; the time and copy come in its place when it goes.
            out[out.lastIndex] = bare(out.last())
            out += line
        }
        for (o in waiting.values) {
            if (o.line?.mark != SendMark.Failed && (o.line?.tone ?: SendTone.Quiet) == SendTone.Quiet && !o.isUploading) isSending = true
            out += bubble(o, out.lastOrNull()?.kind)
            line(o)?.let { out += it }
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
        val blocks = Prose.user(key, o.text, o.attachments).mapIndexed { i, b -> if (i == 0) b.placed(top = b.top + above) else b }
        return Entry(key, EntryKind.User, blocks, EntryText(o.id, o.text, isUser = true)).also { bubbles[o.id] = above to it }
    }

    private fun line(o: Outgoing): Entry? {
        if (o.line == null) return null
        lines[o.id]?.let { if ((it.blocks[0] as StatusBlock).message == o) return it }
        val key = "o:${o.id}"
        return Entry(key, EntryKind.Status, listOf(StatusBlock(BlockKey(key, BlockKey.STATUS), 0f, o))).also { lines[o.id] = it }
    }
}
