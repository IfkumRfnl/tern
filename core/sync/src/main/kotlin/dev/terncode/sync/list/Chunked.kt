package dev.terncode.sync.list

/**
 * An immutable list in blocks of 64. Replacing or appending one element copies its block and the short table of blocks,
 * so it costs the same in a list of 100 and of 5,000; every other block and every other element is shared. Equal to itself
 * only (docs/decisions/008.13): a change makes another list, and comparing thousands of elements is never worth it.
 */
class Chunked<T> private constructor(private val blocks: Array<Array<Any?>>, override val size: Int) : AbstractList<T>(), RandomAccess {
    @Suppress("UNCHECKED_CAST")
    override fun get(index: Int): T {
        if (index < 0 || index >= size) throw IndexOutOfBoundsException("$index of $size")
        return blocks[index ushr SHIFT][index and MASK] as T
    }

    fun with(index: Int, element: T): Chunked<T> {
        if (index < 0 || index >= size) throw IndexOutOfBoundsException("$index of $size")
        val table = blocks.clone()
        table[index ushr SHIFT] = table[index ushr SHIFT].clone().also { it[index and MASK] = element }
        return Chunked(table, size)
    }

    operator fun plus(element: T): Chunked<T> {
        val block = size ushr SHIFT
        if (block == blocks.size) return Chunked(blocks.plusElement(Array<Any?>(1) { element }), size + 1)
        val table = blocks.clone()
        table[block] = table[block].copyOf(table[block].size + 1).also { it[size and MASK] = element }
        return Chunked(table, size + 1)
    }

    /** Blocks before the first one that changes are shared. */
    fun inserted(index: Int, element: T): Chunked<T> {
        if (index == size) return plus(element)
        return rebuiltFrom(index, size + 1) { at -> if (at < index) get(at) else if (at == index) element else get(at - 1) }
    }

    fun removed(index: Int): Chunked<T> = rebuiltFrom(index, size - 1) { at -> if (at < index) get(at) else get(at + 1) }

    private inline fun rebuiltFrom(index: Int, newSize: Int, element: (Int) -> T): Chunked<T> {
        val keep = index ushr SHIFT
        val table = Array((newSize + MASK) ushr SHIFT) { b ->
            if (b < keep) return@Array blocks[b]
            val start = b shl SHIFT
            Array<Any?>(minOf(BLOCK, newSize - start)) { element(start + it) }
        }
        return Chunked(table, newSize)
    }

    override fun equals(other: Any?) = this === other

    override fun hashCode(): Int = System.identityHashCode(this)

    override fun iterator(): Iterator<T> = object : Iterator<T> {
        private var at = 0

        override fun hasNext() = at < size

        override fun next(): T = if (at < size) get(at++) else throw NoSuchElementException()
    }

    /** The first index at which the lists differ by identity; the shorter size if one starts the other. Shared blocks are not looked into. */
    fun firstDifference(other: Chunked<T>): Int {
        val end = minOf(size, other.size)
        var at = 0
        while (at < end) {
            val block = at ushr SHIFT
            if (blocks[block] === other.blocks[block]) {
                at = minOf(end, (block + 1) shl SHIFT)
                continue
            }
            if (get(at) !== other[at]) return at
            at++
        }
        return end
    }

    companion object {
        private const val SHIFT = 6
        private const val BLOCK = 1 shl SHIFT
        private const val MASK = BLOCK - 1
        private val EMPTY = Chunked<Any?>(emptyArray(), 0)

        @Suppress("UNCHECKED_CAST")
        fun <T> empty(): Chunked<T> = EMPTY as Chunked<T>

        fun <T> of(list: List<T>): Chunked<T> {
            if (list is Chunked<T>) return list
            if (list.isEmpty()) return empty()
            @Suppress("UNCHECKED_CAST")
            val all = (list as List<Any?>).toTypedArray()
            val blocks = Array((all.size + MASK) ushr SHIFT) { b -> all.copyOfRange(b shl SHIFT, minOf(all.size, (b + 1) shl SHIFT)) }
            return Chunked(blocks, all.size)
        }
    }
}
