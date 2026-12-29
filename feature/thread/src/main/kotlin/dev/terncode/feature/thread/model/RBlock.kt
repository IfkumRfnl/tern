package dev.terncode.feature.thread.model

import dev.terncode.feature.thread.view.AttachmentMark
import dev.terncode.feature.thread.view.Outgoing
import dev.terncode.markdown.Align
import dev.terncode.markdown.CodeKind
import dev.terncode.markdown.Target
import java.io.Serializable

/** What an item of the list is, for good: the same while its content grows. The list asks for something it could save. */
class BlockKey(val entry: String, val part: Long) : Serializable {
    private val hash = entry.hashCode() * 31 + part.hashCode()
    override fun hashCode() = hash
    override fun equals(other: Any?) = this === other || (other is BlockKey && part == other.part && entry == other.entry)
    override fun toString() = "$entry/$part"

    companion object {
        // Markdown has keys from 0 on.
        const val HEAD = -1L
        const val ACTS = -2L
        const val STATUS = -3L
        const val ATTACHMENTS = -4L
        const val DETAIL = -5L
        const val MORE = -6L
        const val VIEWED = -7L
        const val WORKFLOW = -8L

        /** Above a message of the user: a new session, another model. Each further one a step lower. */
        const val DIVIDER = -10L
        private const val serialVersionUID = 1L
    }
}

/** Where a block stands in the raised card of a user's message, or in a row of steps: which of the ends it draws. */
enum class CardPart(val first: Boolean, val last: Boolean) {
    None(false, false), Only(true, true), First(true, false), Middle(false, false), Last(false, true);

    companion object {
        fun of(index: Int, count: Int): CardPart = when {
            count == 1 -> Only
            index == 0 -> First
            index == count - 1 -> Last
            else -> Middle
        }
    }
}

/**
 * One item of the timeline. Immutable; the next version of it is another object under the same key. [top] is the room
 * above it in dp. [drawn] belongs to the renderer: what it has made of the block, for one look and width.
 */
sealed class RBlock(val key: BlockKey, val top: Float, val card: CardPart = CardPart.None) {
    @Volatile
    @JvmField
    internal var drawn: Any? = null

    /** The round of the renderer that last wanted it. Only the text thread touches it. */
    @JvmField
    internal var wanted = 0

    /** The quotes and list items it stands in. */
    open val nest: Nest get() = Nest.NONE

    protected abstract fun copy(top: Float, card: CardPart): RBlock

    protected abstract fun sameContent(other: RBlock): Boolean

    /** The same block in another place. */
    fun placed(top: Float = this.top, card: CardPart = this.card): RBlock = if (top == this.top && card == this.card) this else copy(top, card)

    /** Everything that is drawn is the same. */
    fun looksLike(other: RBlock): Boolean = this === other ||
        (javaClass === other.javaClass && key == other.key && top == other.top && card == other.card && sameContent(other))

    override fun toString() = "${javaClass.simpleName}($key)"
}

/** [Alert]: the title of an alert, the first line of its quote. [Fold]: the summary of a `<details>`, after its arrow. */
enum class TextRole { Body, Heading, Html, Alert, Fold }

/** [level]: of a heading, 1 to 6; 0 where it is not known. Of a fold, 1 while it is open. */
class TextBlock(key: BlockKey, top: Float, val role: TextRole, val text: RText, override val nest: Nest, card: CardPart = CardPart.None, val level: Int = 0) : RBlock(key, top, card) {
    override fun copy(top: Float, card: CardPart) = TextBlock(key, top, role, text, nest, card, level)
    override fun sameContent(other: RBlock) = other is TextBlock && role == other.role && level == other.level && nest == other.nest && text == other.text
}

class RuleBlock(key: BlockKey, top: Float, override val nest: Nest, card: CardPart = CardPart.None) : RBlock(key, top, card) {
    override fun copy(top: Float, card: CardPart) = RuleBlock(key, top, nest, card)
    override fun sameContent(other: RBlock) = other is RuleBlock && nest == other.nest
}

/** The whole of a piece of code, in the chunks it was parsed in. */
class CodeText(val chunks: List<String>) {
    val all: String get() = chunks.joinToString("\n")

    override fun equals(other: Any?) = this === other || (other is CodeText && chunks == other.chunks)
    override fun hashCode() = chunks.size
}

/** [label] stands on the block, [language] picks the colours, [path] is there for a diff that names its file. */
data class CodeInfo(val kind: CodeKind, val language: String, val label: String, val path: String = "") {
    val isDiff: Boolean get() = kind == CodeKind.CODE && (language == "diff" || language == "patch")
}

/**
 * A fence, an indented block or a formula. Never more than one item: only [head], its first lines, can stand in the
 * timeline; [lines] counts all of them and the rest is in the viewer. Not [complete] while it is still being written.
 */
class CodeBlock(
    key: BlockKey,
    top: Float,
    val info: CodeInfo,
    val lines: Int,
    val code: CodeText,
    override val nest: Nest,
    val complete: Boolean,
    card: CardPart = CardPart.None,
) : RBlock(key, top, card) {
    val head: String = BlockMaker.firstLines(code.chunks.first(), BlockMaker.CODE_HEAD)

    override fun copy(top: Float, card: CardPart) = CodeBlock(key, top, info, lines, code, nest, complete, card)
    override fun sameContent(other: RBlock) = other is CodeBlock && info == other.info && lines == other.lines &&
        complete == other.complete && nest == other.nest && code == other.code
}

/** Up to 40 rows; every piece carries the header. The columns are measured on [sample], the same for all pieces of one table. */
class TableBlock(
    key: BlockKey,
    top: Float,
    val aligns: List<Align>,
    val head: List<RText>,
    val rows: List<List<RText>>,
    val sample: List<List<RText>>,
    val ends: CardPart,
    override val nest: Nest = Nest.NONE,
) : RBlock(key, top) {
    override fun copy(top: Float, card: CardPart) = TableBlock(key, top, aligns, head, rows, sample, ends, nest)
    override fun sameContent(other: RBlock) = other is TableBlock && aligns == other.aligns && ends == other.ends &&
        nest == other.nest && head == other.head && rows == other.rows && sample == other.sample
}

/** A picture on its own, at a size that is known before it is there. */
class PictureBlock(key: BlockKey, top: Float, val target: Target, val alt: String, override val nest: Nest, card: CardPart = CardPart.None) : RBlock(key, top, card) {
    override fun copy(top: Float, card: CardPart) = PictureBlock(key, top, target, alt, nest, card)
    override fun sameContent(other: RBlock) = other is PictureBlock && target == other.target && alt == other.alt && nest == other.nest
}

class AttachmentsBlock(key: BlockKey, top: Float, val files: List<AttachmentMark>, card: CardPart) : RBlock(key, top, card) {
    override fun copy(top: Float, card: CardPart) = AttachmentsBlock(key, top, files, card)
    override fun sameContent(other: RBlock) = other is AttachmentsBlock && files == other.files
}

/**
 * Under a reply: copy, fork where it [forks], and its time. [user]: under the user's message, at the right, its time and copy, and before them
 * [switched], the model or effort it changed to, and [badge], what became of a message that was sent into the running turn;
 * under an open message of another agent also the way to its thread, [sender].
 */
class ActsBlock(key: BlockKey, top: Float, val messageId: String, val time: String, val user: Boolean = false, val plan: Boolean = false, val switched: String = "", val badge: String = "", val sender: SenderMark? = null, val forks: Boolean = false) : RBlock(key, top) {
    override fun copy(top: Float, card: CardPart) = ActsBlock(key, top, messageId, time, user, plan, switched, badge, sender, forks)
    override fun sameContent(other: RBlock) = other is ActsBlock && time == other.time && user == other.user && plan == other.plan && switched == other.switched && badge == other.badge && sender == other.sender && forks == other.forks
}

/** How many agents a run started, and how many of them work. */
data class AgentCount(val active: Int, val total: Int) {
    val label: String get() = if (active > 0) "$active active ${agents(active)}" else "$total ${agents(total)}"

    private fun agents(n: Int) = if (n == 1) "agent" else "agents"
}

/**
 * The line a settled run folds behind: `Worked for 46s`, and quieter what it did. With [since], in ms, the run goes on and
 * the line counts, `Working for 3m`, where the other will stand; with agents its work is behind it. [agents] opens their sheet.
 */
class FoldBlock(key: BlockKey, top: Float, val label: String, val work: WorkSummary, val open: Boolean, val since: Long = 0, val agents: AgentCount? = null) : RBlock(key, top) {
    val live: Boolean get() = since > 0

    /** Of a run that goes on it only shows the work its agents stand for. */
    val words: String get() = if (!live) label else if (open) "Hide work" else "Show work"

    override fun copy(top: Float, card: CardPart) = FoldBlock(key, top, label, work, open, since, agents)
    override fun sameContent(other: RBlock) = other is FoldBlock && label == other.label && work == other.work && open == other.open && since == other.since && agents == other.agents
}

/** The thread an agent sent a message from: [environmentId] is set for a linked environment's thread, and [title] is what that calls it. */
data class SenderMark(val threadId: String, val environmentId: String? = null, val title: String? = null) {
    val href: String get() = if (environmentId != null) "t3-thread://v2/$environmentId/$threadId" else "t3-thread://v1/$threadId"
}

/**
 * The one line that another agent's message or an automation's prompt folds behind, in its card: who sent it and, while it
 * is closed, how it begins. [name] stands there until the title of the [sender]'s thread is known.
 */
class SenderBlock(key: BlockKey, top: Float, val name: String, val line: String, val sender: SenderMark?, val open: Boolean, card: CardPart = CardPart.Only) : RBlock(key, top, card) {
    override fun copy(top: Float, card: CardPart) = SenderBlock(key, top, name, line, sender, open, card)
    override fun sameContent(other: RBlock) = other is SenderBlock && name == other.name && line == other.line && sender == other.sender && open == other.open

    fun opened() = SenderBlock(key, top, name, line, sender, open = true, card)
}

/** At the end of a long message of the user, in its card: shows all of it, or less again. */
class MoreBlock(key: BlockKey, top: Float, val open: Boolean, card: CardPart) : RBlock(key, top, card) {
    override fun copy(top: Float, card: CardPart) = MoreBlock(key, top, open, card)
    override fun sameContent(other: RBlock) = other is MoreBlock && open == other.open
}

/** What became of a message this phone sent. */
class StatusBlock(key: BlockKey, top: Float, val message: Outgoing) : RBlock(key, top) {
    override fun copy(top: Float, card: CardPart) = StatusBlock(key, top, message)
    override fun sameContent(other: RBlock) = other is StatusBlock && message.line == other.message.line
}

/** The one line of a work group. */
class WorkBlock(key: BlockKey, top: Float, val work: WorkSummary, val open: Boolean) : RBlock(key, top) {
    override fun copy(top: Float, card: CardPart) = WorkBlock(key, top, work, open)
    override fun sameContent(other: RBlock) = other is WorkBlock && open == other.open && work == other.work
}

class StepBlock(key: BlockKey, val step: Step, place: CardPart, val open: Boolean) : RBlock(key, 0f, place) {
    override fun copy(top: Float, card: CardPart) = StepBlock(key, step, card, open)
    override fun sameContent(other: RBlock) = other is StepBlock && open == other.open && step.looksLike(other.step)
}

/** The inside of an open step; its content comes to the screen by itself. */
class DetailBlock(key: BlockKey, val step: Step, place: CardPart) : RBlock(key, 0f, place) {
    override fun copy(top: Float, card: CardPart) = DetailBlock(key, step, card)
    override fun sameContent(other: RBlock) = other is DetailBlock && step.item === other.step.item
}

enum class NoteMark { Check, No, Stop, Info, Warning, Compact, Handoff, Fork, Thread, Lock, Link, Mail, Bell, Plan, Question, Session, Switch }

/** A line of its own. [title]: over the words, in red when it is [bad]. [divides]: across the thread, its words in the middle (T3 `ThreadContextDivider`). */
class NoteBlock(key: BlockKey, top: Float, val mark: NoteMark, val text: RText, val bad: Boolean = false, val title: String = "", val divides: Boolean = false) : RBlock(key, top) {
    /** As it is read aloud and copied. */
    val words: String get() = if (title.isEmpty()) text.text else if (text.text.isEmpty()) title else "$title: ${text.text}"

    override fun copy(top: Float, card: CardPart) = NoteBlock(key, top, mark, text, bad, title, divides)
    override fun sameContent(other: RBlock) = other is NoteBlock && mark == other.mark && bad == other.bad && title == other.title && divides == other.divides && text == other.text
}

/** One side of a handoff: an account of the machine's, and the model where it is known. */
data class HandoffEnd(val instance: String, val model: String = "")

data class Handoff(val from: List<HandoffEnd>, val to: HandoffEnd)

/** The thread's context went to another agent (T3 `ThreadHandoffDivider`). */
class HandoffBlock(key: BlockKey, top: Float, val ends: Handoff, val bad: Boolean) : RBlock(key, top) {
    override fun copy(top: Float, card: CardPart) = HandoffBlock(key, top, ends, bad)
    override fun sameContent(other: RBlock) = other is HandoffBlock && ends == other.ends && bad == other.bad
}

/** Where the phases of the workflow stand whose script opened the thread. What they are comes with the frame, from the thread that started it. */
class WorkflowBlock(key: BlockKey, top: Float) : RBlock(key, top) {
    override fun copy(top: Float, card: CardPart) = WorkflowBlock(key, top)
    override fun sameContent(other: RBlock) = other is WorkflowBlock
}

/** Questions the user has answered: a line with the answers beside them, which opens to each. */
class AnswersBlock(key: BlockKey, top: Float, val all: List<Answered>) : RBlock(key, top) {
    override fun copy(top: Float, card: CardPart) = AnswersBlock(key, top, all)
    override fun sameContent(other: RBlock) = other is AnswersBlock && all == other.all
}

class UnsupportedBlock(key: BlockKey, top: Float, val name: String) : RBlock(key, top) {
    override fun copy(top: Float, card: CardPart) = UnsupportedBlock(key, top, name)
    override fun sameContent(other: RBlock) = other is UnsupportedBlock && name == other.name
}

/** The pictures the tools of a work group opened, under its line whether it is open or not (T3 `viewedImagePath`). */
class ViewedBlock(key: BlockKey, top: Float, val pictures: List<AttachmentMark>) : RBlock(key, top) {
    override fun copy(top: Float, card: CardPart) = ViewedBlock(key, top, pictures)
    override fun sameContent(other: RBlock) = other is ViewedBlock && pictures == other.pictures
}

/** A helper the agent started, `SubagentRow`; with [others] of the same turn, T3's group of them (`ThreadSubagentGroup`). */
class AgentBlock(key: BlockKey, top: Float, val agent: AgentCard, val others: List<AgentCard> = emptyList()) : RBlock(key, top) {
    override fun copy(top: Float, card: CardPart) = AgentBlock(key, top, agent, others)
    override fun sameContent(other: RBlock) = other is AgentBlock && agent == other.agent && others == other.others
}

class PageBlock(key: BlockKey, top: Float, val page: PageRef) : RBlock(key, top) {
    override fun copy(top: Float, card: CardPart) = PageBlock(key, top, page)
    override fun sameContent(other: RBlock) = other is PageBlock && page == other.page
}
