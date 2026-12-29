package dev.terncode.design.text

import kotlin.math.sqrt

/**
 * How wide the columns of a table are, without what is between them: as wide as the screen while their words can be read
 * so, and only else wider than it, to be moved sideways. A small table is as wide as its words. Everything in pixels.
 */
object ColumnWidths {
    /**
     * [least]: the narrowest a column may be; [natural]: its longest cell on one line; [room]: for all of them; [wide]: where a
     * long text ends its line when the table does not fit.
     */
    fun of(least: IntArray, natural: IntArray, room: Int, wide: Int): IntArray {
        if (least.isEmpty()) return least
        val full = natural.sum()
        if (full <= room * SMALL) return natural.copyOf()
        if (full <= room) return IntArray(natural.size) { natural[it] + ((room - full).toLong() * natural[it] / maxOf(1, full)).toInt() }
        if (least.sum() > room) return IntArray(natural.size) { maxOf(least[it], minOf(natural[it], wide)) }
        // A long text gets more, but not all: by the root of what it lacks, rows come out about as high as they can be low.
        val widths = least.copyOf()
        var left = room - widths.sum()
        while (left > 0) {
            val wants = widths.indices.filter { widths[it] < natural[it] }
            val all = wants.sumOf { sqrt((natural[it] - least[it]).toDouble()) }
            val before = left
            for (c in wants) {
                val more = minOf(natural[c] - widths[c], (before * sqrt((natural[c] - least[c]).toDouble()) / all).toInt(), left)
                widths[c] += more
                left -= more
            }
            if (left == before) break
        }
        widths[widths.size - 1] += left
        return widths
    }

    /** The narrowest a column with cells up to [natural] and a longest word of [word] may be: no tower of single words, and no long name that pushes the rest away. */
    fun least(natural: Int, word: Int, some: Int, most: Int): Int = minOf(natural, maxOf(some, minOf(word, most)))

    /** dp for [least] and [of]. */
    const val SOME = 88f
    const val MOST = 132f
    const val WIDE = 220f

    /** Of the room: up to here a table is not stretched. */
    private const val SMALL = 0.75f
}
