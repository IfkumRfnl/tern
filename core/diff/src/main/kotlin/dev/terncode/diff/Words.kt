package dev.terncode.diff

/** The stretch of a line that differs from its partner: [from] until [to]. Empty when there is nothing to mark. */
class Stretch(val from: Int, val to: Int) {
    val isEmpty: Boolean get() = to <= from

    companion object {
        val NONE = Stretch(0, 0)
    }
}

/**
 * Which words of a file's lines differ. A run of removed lines and the added ones right behind it are paired line by line; worked
 * out for one run when one of its lines is first asked for. One thread.
 */
class Words(private val file: PatchFile) {
    private val known = HashMap<Int, Stretch>()

    fun of(line: Int): Stretch {
        if (file.kind(line) == LineKind.Same) return Stretch.NONE
        known[line]?.let { return it }
        val hunk = file.hunks.firstOrNull { line in it.first until it.end } ?: return Stretch.NONE
        var first = line
        while (first > hunk.first && file.kind(first - 1) == LineKind.Added) first--
        while (first > hunk.first && file.kind(first - 1) == LineKind.Removed) first--
        var middle = first
        while (middle < hunk.end && file.kind(middle) == LineKind.Removed) middle++
        var end = middle
        while (end < hunk.end && file.kind(end) == LineKind.Added) end++
        for (i in first until end) known[i] = Stretch.NONE
        for (i in 0 until minOf(middle - first, end - middle)) pair(first + i, middle + i)
        return known[line] ?: Stretch.NONE
    }

    private fun pair(old: Int, new: Int) {
        val a = file.text(old)
        val b = file.text(new)
        if (a.length > MOST || b.length > MOST) return
        val (x, y) = differing(a, b) ?: return
        known[old] = x
        known[new] = y
    }

    companion object {
        /** A longer line is not prose or code that somebody reads word by word. */
        private const val MOST = 2_000

        /** Whole words. Null when less than a third of the line stays the same: then the line as a whole has changed. */
        fun differing(old: String, new: String): Pair<Stretch, Stretch>? {
            val shortest = minOf(old.length, new.length)
            var start = 0
            while (start < shortest && old[start] == new[start]) start++
            while (start > 0 && isWord(old[start - 1]) && (isWordAt(old, start) || isWordAt(new, start))) start--
            var tail = 0
            while (tail < shortest - start && old[old.length - 1 - tail] == new[new.length - 1 - tail]) tail++
            while (tail > 0 && isWord(old[old.length - tail]) && (isWordAt(old, old.length - tail - 1) || isWordAt(new, new.length - tail - 1))) tail--
            val same = old.substring(0, start).trim().length + old.substring(old.length - tail).trim().length
            if (same * 10 < maxOf(old.trim().length, new.trim().length) * 3) return null
            return Stretch(start, old.length - tail) to Stretch(start, new.length - tail)
        }

        private fun isWord(c: Char) = c == '_' || c.isLetterOrDigit()
        private fun isWordAt(text: String, at: Int) = at in text.indices && isWord(text[at])
    }
}
