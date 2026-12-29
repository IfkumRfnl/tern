package dev.terncode.markdown.highlight

/** A set of words with a kind each, looked up in place: no substring, no boxing. */
internal class Words(vararg groups: Pair<Int, String>, private val ignoreCase: Boolean = false) {
    private val mask: Int
    private val words: Array<String?>
    private val kinds: ByteArray
    private val longest: Int

    init {
        val all = groups.flatMap { (kind, list) -> list.split(' ').filter { it.isNotEmpty() }.map { it to kind } }
        var size = 16
        while (size < all.size * 3) size *= 2
        mask = size - 1
        words = arrayOfNulls(size)
        kinds = ByteArray(size)
        longest = all.maxOfOrNull { it.first.length } ?: 0
        for ((word, kind) in all) put(word, kind)
    }

    private fun put(word: String, kind: Int) {
        var at = hash(word, 0, word.length) and mask
        while (words[at] != null) {
            if (words[at] == word) return
            at = (at + 1) and mask
        }
        words[at] = word
        kinds[at] = kind.toByte()
    }

    private fun hash(text: String, from: Int, to: Int): Int {
        var hash = 0
        for (at in from until to) hash = hash * 31 + (if (ignoreCase) lower(text[at]) else text[at]).code
        return hash xor (hash ushr 15)
    }

    private fun lower(char: Char) = if (char in 'A'..'Z') char + 32 else char

    /** The kind of `text[from, to)`, or -1. */
    fun kind(text: String, from: Int, to: Int): Int {
        if (to - from > longest) return -1
        var at = hash(text, from, to) and mask
        while (true) {
            val word = words[at] ?: return -1
            if (word.length == to - from && text.regionMatches(from, word, 0, word.length, ignoreCase)) return kinds[at].toInt()
            at = (at + 1) and mask
        }
    }
}
