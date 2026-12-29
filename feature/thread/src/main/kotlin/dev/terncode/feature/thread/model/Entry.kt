package dev.terncode.feature.thread.model

/** [Fold]: the line that a settled run folds behind. */
enum class EntryKind { User, Prose, Plan, Work, Note, Answers, Unsupported, Status, Shown, Sent, Fold, Agent }

/**
 * The facts on the line of a work group. [running] is there while it goes on: what is being done, which the run strip
 * says. [said]: T3's sentence of what the group did, "Ran 3 commands and changed 1 file"; while it goes on, of the steps
 * that are over. [icon]: of what its tools belong to, while nothing of it runs.
 */
data class WorkSummary(val steps: Int, val files: Int, val ms: Long, val running: StepLine? = null, val said: String = "", val failed: Boolean = false, val icon: ToolIcon? = null)

/** What the actions of an entry work on. */
class EntryText(
    val messageId: String,
    val text: String,
    val isUser: Boolean,
    /** Whether a new thread can start from here; of a reply as in T3's `canForkProjectedAssistantItem`. */
    val forks: Boolean = isUser,
)

/**
 * One message, work group or line of the thread: some neighbouring items of the list. Immutable; the same object as long
 * as nothing of it changes.
 */
class Entry internal constructor(
    val key: String,
    val kind: EntryKind,
    val blocks: List<RBlock>,
    /** Of a message; null for everything else. */
    val text: EntryText? = null,
    val steps: List<Step> = emptyList(),
    internal val source: EntrySource? = null,
    /** The run it belongs to; null where none or not known. */
    val runId: String? = null,
    /** Of a fold: what it hides, in their order, and what stood between them. */
    internal val inner: List<Entry> = emptyList(),
) {
    /** Of an agents' row. */
    internal val agents: List<AgentCard> get() = source?.pieces.orEmpty().mapNotNull { (it as? Piece.Agent)?.card }

    override fun toString() = "$kind $key (${blocks.size})"
}

/** What an entry was made of, to see whether it has to be made again. */
internal class EntrySource(val pieces: List<Piece>, val prose: Prose?, val around: Around) {
    fun isOf(other: List<Piece>): Boolean {
        if (pieces.size != other.size) return false
        for (i in pieces.indices) if (pieces[i] !== other[i]) return false
        return true
    }
}

/** What its neighbours and the run say about an entry: the room above it, the time under it, what is being done. */
internal data class Around(val top: Float, val time: String?, val running: StepLine?)

/** Room between entries, in dp: `.it+.it`, `.it.user`, `.wh`. */
internal object EntryGaps {
    private const val PLAIN = 12f
    private const val USER = 20f
    private const val AFTER_USER = 4f
    private const val AFTER_NOTE = 4f

    /** A work line is as high as a finger needs; its words shall not stand further from the text than paragraphs do. */
    private const val WORK = -10f

    fun above(previous: EntryKind?, kind: EntryKind): Float {
        if (previous == null) return 0f
        val base = if (kind == EntryKind.User) USER else PLAIN
        val own = if (kind == EntryKind.Work) WORK else 0f
        val before = when (previous) {
            EntryKind.User -> AFTER_USER
            EntryKind.Work -> WORK
            EntryKind.Note -> if (kind == EntryKind.Prose) AFTER_NOTE else 0f
            else -> 0f
        }
        return maxOf(0f, base + own + before)
    }
}

/** The items of the list: entries one after the other. Immutable; reading an item costs a few steps in any length. */
class RenderList(val entries: List<Entry>) {
    private val starts = IntArray(entries.size + 1)

    init {
        for (i in entries.indices) starts[i + 1] = starts[i] + entries[i].blocks.size
    }

    val size: Int get() = starts[entries.size]

    /** The entry that item [index] is of. */
    fun entryAt(index: Int): Int {
        var low = 0
        var high = entries.size - 1
        while (low < high) {
            val mid = (low + high + 1) ushr 1
            if (starts[mid] <= index) low = mid else high = mid - 1
        }
        // Entries without items share their start with the next one.
        return low
    }

    operator fun get(index: Int): RBlock {
        val entry = entryAt(index)
        return entries[entry].blocks[index - starts[entry]]
    }

    fun start(entry: Int): Int = starts[entry]

    /** [b], which another list had at [index], as it is in this one; [b] itself where this one has another item. */
    fun newest(index: Int, b: RBlock): RBlock = if (index < size) get(index).takeIf { it.key == b.key } ?: b else b

    companion object {
        val EMPTY = RenderList(emptyList())
    }
}

/** What to do to a list on screen that shows one [RenderList] and shall show the next. Nothing is compared but identity and keys. */
class ListDelta private constructor(val sameItems: Boolean, val changed: List<RBlock>) {
    companion object {
        /** [changed] are items that were there before and are other objects now. */
        fun between(old: RenderList, new: RenderList): ListDelta {
            var same = old.entries.size == new.entries.size
            val changed = ArrayList<RBlock>()
            for (i in new.entries.indices) {
                val a = old.entries.getOrNull(i)
                val b = new.entries[i]
                if (a === b) continue
                if (a == null || a.key != b.key) {
                    same = false
                    continue
                }
                if (!compare(a.blocks, b.blocks, changed)) same = false
            }
            return ListDelta(same, changed)
        }

        private fun compare(a: List<RBlock>, b: List<RBlock>, changed: MutableList<RBlock>): Boolean {
            var same = a.size == b.size
            for (i in 0 until minOf(a.size, b.size)) {
                if (a[i] === b[i]) continue
                if (a[i].key != b[i].key) {
                    same = false
                    continue
                }
                changed += b[i]
                // What was a paragraph can become a table as it is written: another kind of item.
                if (a[i].javaClass !== b[i].javaClass) same = false
            }
            return same
        }
    }
}
