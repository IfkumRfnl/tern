package dev.terncode.feature.thread.model

import dev.terncode.feature.thread.view.ViewedPicture
import dev.terncode.protocol.model.DynamicToolItem
import dev.terncode.protocol.model.ItemStatus
import dev.terncode.protocol.model.ViewedImages
import java.time.LocalDate
import java.time.ZoneId

/** Makes entries from drafts and takes over what the [old] ones already have; blocks also from [seed], which shows the same thread. */
internal class EntryMaker(private val old: List<Entry>, private val zone: ZoneId, private val seed: Map<String, Entry> = emptyMap(), private val today: LocalDate = LocalDate.now(zone)) {
    private val byKey by lazy(LazyThreadSafetyMode.NONE) { old.associateBy { it.key } }
    private var at = 0

    /** Entries come in their order, so the next one is nearly always the old one at the same place. */
    private fun oldOf(draft: Draft): Entry? {
        val here = old.getOrNull(at++)
        return (if (here?.key == draft.key) here else byKey[draft.key])?.takeIf { it.kind == draft.kind }
    }

    fun entry(draft: Draft, previous: Draft?, next: Draft?, activeRun: String?, lastOfRun: Boolean = next == null || next.kind == EntryKind.User): Entry =
        entry(oldOf(draft), draft, previous, next, activeRun, lastOfRun)

    /** With the entry it was before. */
    fun entry(before: Entry?, draft: Draft, previous: Draft?, next: Draft?, activeRun: String?, lastOfRun: Boolean = next == null || next.kind == EntryKind.User): Entry {
        val around = Around(
            EntryGaps.above(previous?.kind, draft.kind),
            if (draft.kind == EntryKind.User || endsTurn(draft, next, activeRun, lastOfRun)) time(draft) else null,
            if (next == null && draft.kind == EntryKind.Work && activeRun != null && draft.runId == activeRun) Grouping.current(draft.steps) else null,
        )
        val source = before?.source
        if (source != null && source.isOf(draft.pieces) && source.around == around) return before
        val prose = prose(draft, source)
        val blocks = blocks(draft, prose, around, before)
        return Entry(draft.key, draft.kind, blocks, textOf(draft), draft.steps, EntrySource(draft.pieces, prose, around), draft.runId)
    }

    /**
     * T3's `showAssistantMeta`: the last reply of a run that has settled, whatever comes after it in the run (a
     * notification, a note). A reply without a run keeps the prototype's `isTurnEnd`.
     */
    private fun endsTurn(draft: Draft, next: Draft?, activeRun: String?, lastOfRun: Boolean): Boolean {
        if (draft.kind != EntryKind.Prose || (draft.pieces.first() as Piece.Prose).item.streaming) return false
        // A note sent beside the turn is never its answer.
        if ((draft.pieces.first() as Piece.Prose).item.delivery == ASYNC) return false
        val run = draft.runId ?: return if (next == null) activeRun == null else next.kind == EntryKind.User
        return lastOfRun && run != activeRun
    }

    private fun time(draft: Draft): String {
        val piece = draft.pieces.first()
        val ms = if (piece is Piece.User) millis(piece.item.startedAt) ?: millis(piece.item.updatedAt)
        else (piece as Piece.Prose).item.let { millis(it.completedAt) ?: millis(it.updatedAt) }
        return ms?.let { stamp(it, zone, today) }.orEmpty()
    }

    private fun prose(draft: Draft, before: EntrySource?): Prose? {
        val piece = draft.pieces.first()
        val (text, streaming) = when (piece) {
            is Piece.Prose -> piece.item.text to piece.item.streaming
            is Piece.Plan -> piece.item.markdown to piece.item.streaming
            is Piece.Sent -> piece.text to false
            else -> return null
        }
        return before?.prose?.next(draft.key, text, streaming) ?: Prose.agent(draft.key, text, streaming)
    }

    private fun blocks(draft: Draft, prose: Prose?, around: Around, before: Entry?): List<RBlock> {
        val key = draft.key
        val made = when (val piece = draft.pieces.first()) {
            is Piece.User -> userBlocks(draft, piece, around.time.orEmpty(), before)
            is Piece.Prose -> prose!!.shown + listOfNotNull(around.time?.let { ActsBlock(BlockKey(key, BlockKey.ACTS), ACTS_TOP, piece.item.messageId, it, forks = forks(piece)) })
            // T3 ProposedPlanCard: Copy plan and Save plan to workspace on the card, once it is all there.
            is Piece.Plan -> listOf(NoteBlock(BlockKey(key, BlockKey.HEAD), 0f, NoteMark.Plan, RText.plain("Proposed plan"))) + shifted(prose!!.shown) +
                listOfNotNull(if (piece.item.streaming) null else ActsBlock(BlockKey(key, BlockKey.ACTS), ACTS_TOP, "", "", plan = true))
            is Piece.Work -> listOf(WorkBlock(BlockKey(key, BlockKey.HEAD), 0f, summary(draft.steps, around.running), open = false)) + viewed(key, draft.steps)
            is Piece.Note -> listOf(if (piece.handoff != null) HandoffBlock(BlockKey(key, BlockKey.HEAD), 0f, piece.handoff, piece.bad) else NoteBlock(BlockKey(key, BlockKey.HEAD), 0f, piece.mark, piece.text, piece.bad, piece.title, piece.divides))
            is Piece.Answers -> listOf(AnswersBlock(BlockKey(key, BlockKey.HEAD), 0f, piece.all))
            is Piece.Sent -> (if (piece.workflow) withPhases(key, prose!!.shown) else prose!!.shown) + ActsBlock(BlockKey(key, BlockKey.ACTS), ACTS_TOP, "", "")
            is Piece.Shown -> listOf(PageBlock(BlockKey(key, BlockKey.HEAD), 0f, piece.page))
            is Piece.Unsupported -> listOf(UnsupportedBlock(BlockKey(key, BlockKey.HEAD), 0f, piece.name))
            is Piece.Agent -> listOf(AgentBlock(BlockKey(key, BlockKey.HEAD), 0f, piece.card, draft.pieces.drop(1).mapNotNull { (it as? Piece.Agent)?.card }))
            Piece.Hidden -> emptyList()
        }
        return settled(made, around.top, before)
    }

    /** Under the name of the workflow and what it is for, over its script. */
    private fun withPhases(key: String, blocks: List<RBlock>): List<RBlock> {
        val at = blocks.indexOfFirst { it is CodeBlock }.let { if (it < 0) blocks.size else it }
        return blocks.take(at) + WorkflowBlock(BlockKey(key, BlockKey.WORKFLOW), 0f) + blocks.drop(at)
    }

    private fun userBlocks(draft: Draft, piece: Piece.User, time: String, before: Entry?): List<RBlock> {
        val was = before?.source?.pieces?.firstOrNull() as? Piece.User
        if (was != null && was.item.text == piece.item.text && was.item.attachments == piece.item.attachments && before.source.around.time.orEmpty() == time && sameLook(was, piece)) return before.blocks
        val card = UserCard.blocks(draft.key, piece.says, marksOf(piece.item.messageId, piece.item.attachments), piece.dividers)
        return card + listOfNotNull(UserCard.acts(draft.key, piece, time))
    }

    /** The pictures the group's tools opened, in a row under its line; a read that failed opened none. */
    private fun viewed(key: String, steps: List<Step>): List<RBlock> {
        val marks = steps.mapNotNull { s ->
            val item = s.item as? DynamicToolItem ?: return@mapNotNull null
            if (item.status == ItemStatus.Failed) null else ViewedImages.of(item)?.let { ViewedPicture.mark(item.threadId, it) }
        }.distinct()
        return if (marks.isEmpty()) emptyList() else listOf(ViewedBlock(BlockKey(key, BlockKey.VIEWED), VIEWED_TOP, marks))
    }

    private fun sameLook(a: Piece.User, b: Piece.User) =
        a.says.from == b.says.from && a.says.guest == b.says.guest && a.says.sender?.title == b.says.sender?.title && a.says.steer == b.says.steer && a.switched == b.switched && a.dividers.map { it.text } == b.dividers.map { it.text }

    private fun shifted(blocks: List<RBlock>) = blocks.mapIndexed { i, b -> if (i == 0) b.placed(top = b.top + Gaps.BLOCK) else b }

    /** The room above the entry goes to its first block; an old block that looks the same stays. */
    private fun settled(made: List<RBlock>, top: Float, before: Entry?): List<RBlock> {
        val old = (before ?: seedOf(made))?.blocks.orEmpty()
        return List(made.size) { i ->
            val block = if (i == 0) made[0].placed(top = top + ownTop(made[0])) else made[i]
            old.getOrNull(i)?.takeIf { it === block || (it.key == block.key && it.looksLike(block)) } ?: block
        }
    }

    private fun seedOf(made: List<RBlock>): Entry? = if (seed.isEmpty()) null else made.firstOrNull()?.let { seed[it.key.entry] }

    /** A block that was placed before still has the room of then. */
    private fun ownTop(first: RBlock): Float = when (first) {
        is TextBlock -> if (first.role == TextRole.Heading) Gaps.HEADING else 0f
        is CodeBlock -> Gaps.CODE
        else -> 0f
    }

    /** T3's `canForkProjectedAssistantItem`: a finished reply of a run. */
    private fun forks(piece: Piece.Prose) = piece.item.runId != null && piece.item.status == ItemStatus.Completed

    private fun textOf(draft: Draft): EntryText? = when (val piece = draft.pieces.first()) {
        is Piece.User -> EntryText(piece.item.messageId, piece.says.text, isUser = true)
        is Piece.Prose -> EntryText(piece.item.messageId, piece.item.text, isUser = false, forks = forks(piece))
        is Piece.Plan -> EntryText(piece.item.id, piece.item.markdown, isUser = false)
        is Piece.Sent -> EntryText(piece.id, piece.text, isUser = false)
        else -> null
    }

    companion object {
        /** `delivery` of a note sent beside the turn. */
        const val ASYNC = "async"

        /** `.acts` */
        private const val ACTS_TOP = 4f
        private const val VIEWED_TOP = 4f

        fun summary(steps: List<Step>, running: StepLine?): WorkSummary {
            val from = steps.minOfOrNull { it.startedAt } ?: 0
            val to = steps.maxOfOrNull { endOf(it) } ?: 0
            val files = HashSet<String>()
            for (s in steps) if (s.kind == StepKind.Edit) files += s.files
            val said = WorkWords.said(if (running == null) steps else steps.filter { !it.live })
            return WorkSummary(steps.sumOf { it.count }, files.size, maxOf(0, to - from), running, said.text, said.failed, if (running == null) ToolIcons.ofGroup(steps) else null)
        }
    }
}

/**
 * When a step was over for its run. An agent it started is not waited for: its own run ends when it does, maybe half an
 * hour later, and that is no time this run worked.
 */
internal fun endOf(step: Step): Long = if (step.kind == StepKind.Agent) step.startedAt else step.completedAt ?: step.startedAt

/**
 * The words of a work group: what it did as T3 says it, `Ran 3 commands and changed 1 file`, and quieter how long, ` · 1m 34s`.
 * While it goes on, what is being done now, `Running npm`, as T3's live row.
 */
fun workedWords(work: WorkSummary): Pair<String, String> {
    val time = if (work.running != null || work.ms < 1000) "" else " · ${elapsed(work.ms)}"
    val said = work.running?.text?.ifEmpty { "Working" } ?: work.said.ifEmpty { "Worked" }
    return said to time
}
