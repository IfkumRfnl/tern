package dev.terncode.markdown

enum class LevelKind { QUOTE, BULLET, ORDERED, TASK_OPEN, TASK_DONE }

/**
 * The quotes and list items around a block, outermost first. Packed, so the blocks of one item share one object.
 * [opens] is true where the block is the first of that item or quote, which is where its marker is drawn.
 */
class Frame internal constructor(private val levels: LongArray) {
    val depth: Int get() = levels.size
    fun kind(level: Int): LevelKind = KINDS[(levels[level] and KIND_MASK).toInt()]
    fun opens(level: Int): Boolean = levels[level] and OPENS != 0L

    /** The number to draw for [LevelKind.ORDERED]. Also kept for a task in an ordered list; -1 everywhere else. */
    fun number(level: Int): Long = levels[level] shr NUMBER_SHIFT

    internal fun inside(kind: LevelKind, number: Long): Frame {
        val out = levels.copyOf(levels.size + 1)
        out[levels.size] = (number shl NUMBER_SHIFT) or OPENS or kind.ordinal.toLong()
        return Frame(out)
    }

    /** For the second block of an item: the same levels, all of their markers already drawn. */
    internal fun continued(): Frame {
        for (level in levels) if (level and OPENS != 0L) return Frame(LongArray(levels.size) { levels[it] and OPENS.inv() })
        return this
    }

    /** The outer [depth] levels of a frame without markers to draw. */
    internal fun prefix(depth: Int): Frame = if (depth == 0) NONE else Frame(levels.copyOf(depth))

    override fun equals(other: Any?) = this === other || (other is Frame && levels.contentEquals(other.levels))
    override fun hashCode() = levels.contentHashCode()

    companion object {
        private val KINDS = LevelKind.entries.toTypedArray()
        private const val KIND_MASK = 7L
        private const val OPENS = 8L
        private const val NUMBER_SHIFT = 8
        val NONE = Frame(LongArray(0))
    }
}
