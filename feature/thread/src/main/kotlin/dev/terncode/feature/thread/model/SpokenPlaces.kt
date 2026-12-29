// Ported from T3 Code packages/shared/src/readAloud.ts (alignWords, readAloudShownText, readAloudSourceAtShown,
// readAloudTapAtShown) at bd8b92385 (MIT, see NOTICE). T3 goes by way of the markdown; here the words that are read are
// matched with the words that are shown.
package dev.terncode.feature.thread.model

/** A block of the message that is read. [from] to [to]: the word in its [TextBlock.text]; empty where the block shows no such word, or is marked whole. */
internal data class SpokenMark(val key: BlockKey, val from: Int, val to: Int)

/**
 * Where the words of [spoken], a reply as it is read out, stand in the blocks that show it, and the other way round. Words
 * that are read in another way than they are written (a file, an address) are found between those around them. Made off the
 * main thread; nothing in it changes.
 */
internal class SpokenPlaces(private val spoken: String, blocks: List<RBlock>) {
    private class Word(val key: String, val from: Int, val to: Int, val block: Int = 0)
    private class Place(val key: BlockKey, val text: String, val isWhole: Boolean)

    private val places = blocks.filter { it !is CodeBlock || isSaid(it) }.mapNotNull(::placeOf)
    private val said = wordsOf(spoken, 0)
    private val shown = places.flatMapIndexed { i, p -> wordsOf(p.text, i) }

    /** Of each word of [said], the one of [shown], or -1. */
    private val met = align()

    /** Code is left out by the user's choice: its words would only be in the way of finding the others. */
    private fun isSaid(b: CodeBlock): Boolean =
        b.code.chunks.firstOrNull().orEmpty().lineSequence().map { it.trim().replace(SPACES, " ") }.firstOrNull { l -> l.any { it.isLetterOrDigit() } }?.let { it in spoken } == true

    /** What to mark while [from] to [to] of the spoken text is heard; an empty range is a place only. */
    fun markOf(from: Int, to: Int): SpokenMark? {
        val i = firstEndingAfter(from).takeIf { it < said.size } ?: return null
        var last = i
        while (last + 1 < said.size && said[last + 1].from < to) last++
        val hits = (i..last).mapNotNull { n -> met[n].takeIf { it >= 0 }?.let(shown::get) }
        if (hits.isEmpty()) return between(i, last, to > from)
        val block = hits[0].block
        val place = places[block]
        if (to <= from || place.isWhole) return SpokenMark(place.key, 0, 0)
        val a = hits[0]
        // The voice may say less than a word at a time, as in Chinese: that part of it, where it is written as it is read.
        val whole = said[i]
        // Its marks at the end may differ: a line that is read ends with a stop.
        if (i == last && hits.size == 1 && spoken.regionMatches(whole.from, place.text, a.from, minOf(whole.to - whole.from, a.to - a.from)))
            return SpokenMark(place.key, a.from + (from - whole.from).coerceAtLeast(0), a.from + (to - whole.from).coerceIn(0, a.to - a.from))
        return SpokenMark(place.key, a.from, hits.last { it.block == block }.to)
    }

    /** The words between those that were found, in one block; where they would be of several, the block of the one before. */
    private fun between(i: Int, last: Int, isWord: Boolean): SpokenMark? {
        val before = (i - 1 downTo 0).firstOrNull { met[it] >= 0 }?.let { shown[met[it]] }
        val after = (last + 1 until said.size).firstOrNull { met[it] >= 0 }?.let { shown[met[it]] }
        // A line of its own that has no word as it is read: nothing of it is found on either side.
        val block = when {
            before != null && after != null && before.block != after.block -> {
                val rest = places[before.block].text.substring(before.to)
                if (rest.any { it.isLetterOrDigit() }) before.block
                else if (after.block - before.block > 1) before.block + 1
                else after.block
            }
            else -> before?.block ?: after?.block ?: return null
        }
        val place = places[block]
        if (!isWord || place.isWhole) return SpokenMark(place.key, 0, 0)
        var from = if (before?.block == block) before.to else 0
        var to = if (after?.block == block) after.from else place.text.length
        while (from < to && place.text[from].isWhitespace()) from++
        while (to > from && place.text[to - 1].isWhitespace()) to--
        val isLine = place.text.substring(from, to).let { t -> '\n' !in t && t.any { it.isLetterOrDigit() } }
        return if (isLine) SpokenMark(place.key, from, to) else SpokenMark(place.key, 0, 0)
    }

    /** Where to read from for a tap at [at] of block [key]: that word, or the next of the block, else the block's first. Null: nothing of it is read. */
    fun tapped(key: BlockKey, at: Int): Int? {
        val block = places.indexOfFirst { it.key == key }.takeIf { it >= 0 } ?: return null
        var first: Int? = null
        for (i in said.indices) {
            val w = shown.getOrNull(met[i])?.takeIf { it.block == block } ?: continue
            if (w.to > at && !places[block].isWhole) return said[i].from
            if (first == null) first = said[i].from
        }
        return first
    }

    /** Where to read from for words chosen from [at] of block [key] on: the first of them that is read, or the next one. */
    fun from(key: BlockKey, at: Int): Int? {
        val block = places.indexOfFirst { it.key == key }.takeIf { it >= 0 } ?: return null
        for (i in said.indices) {
            val w = shown.getOrNull(met[i]) ?: continue
            if (w.block > block || w.block == block && w.to > at) return said[i].from
        }
        return null
    }

    private fun firstEndingAfter(at: Int): Int {
        var low = 0
        var high = said.size
        while (low < high) {
            val middle = (low + high) ushr 1
            if (said[middle].to > at) high = middle else low = middle + 1
        }
        return low
    }

    private fun agrees(i: Int, j: Int, length: Int): Boolean {
        for (n in 0 until length) {
            if (i + n >= said.size || j + n >= shown.size) return n > 0
            if (said[i + n].key != shown[j + n].key) return false
        }
        return true
    }

    /** Matches go forward; a skip needs the next words to agree, and a lost match is found again at the next run of equal words. */
    private fun align(): IntArray {
        val out = IntArray(said.size) { -1 }
        val runs by lazy(LazyThreadSafetyMode.NONE) {
            HashMap<String, ArrayDeque<Int>>().also { all -> for (j in 0..shown.size - RUN) all.getOrPut(runAt(shown, j)) { ArrayDeque() } += j }
        }
        fun again(i: Int, after: Int): Int {
            if (i + RUN <= said.size) {
                val at = runs[runAt(said, i)]
                while (at != null && at.isNotEmpty() && at.first() <= after) at.removeFirst()
                at?.firstOrNull()?.let { return it }
            }
            return (maxOf(after + 1, shown.size - RUN + 1) until shown.size).firstOrNull { agrees(i, it, RUN) } ?: -1
        }
        var i = 0
        var j = 0
        // One equal word is trusted only right after a match: elsewhere "the" would be found anywhere.
        var isSure = false
        while (i < said.size && j < shown.size) {
            var a = -1
            var b = -1
            search@ for (distance in 0..NEAR) for (skip in 0..distance) if (agrees(i + skip, j + distance - skip, if (distance == 0 && isSure) 1 else 2)) {
                a = i + skip
                b = j + distance - skip
                break@search
            }
            if (a < 0) again(i, j).takeIf { it >= 0 }?.let {
                a = i
                b = it
            }
            // Past the last word both agree on nothing.
            isSure = a in said.indices && b in shown.indices
            if (!isSure) {
                i++
                continue
            }
            out[a] = b
            i = a + 1
            j = b + 1
        }
        return out
    }

    private companion object {
        const val NEAR = 8
        const val RUN = 3

        /** Split at spaces and after an end that no space may follow, as Chinese, Japanese and Arabic write it. */
        val WORD = Regex("[^\\s。！？؟]*[。！？؟]+[\"'”’)\\]）」』]*|[^\\s。！？؟]+")

        val SPACES = Regex("\\s+")

        fun runAt(words: List<Word>, at: Int) = "${words[at].key} ${words[at + 1].key} ${words[at + 2].key}"

        /** Compared by their letters and digits only. */
        fun wordsOf(text: String, block: Int): List<Word> = WORD.findAll(text).mapNotNull { m ->
            val key = m.value.filter { it.isLetterOrDigit() || it.isSurrogate() }.lowercase()
            if (key.isEmpty()) null else Word(key, m.range.first, m.range.last + 1, block)
        }.toList()

        fun placeOf(b: RBlock): Place? = when (b) {
            is TextBlock -> if (b.key.part < 0) null else Place(b.key, b.text.text, isWhole = false)
            is DetailsBlock -> Place(b.key, b.label.text, isWhole = true)
            is CodeBlock -> Place(b.key, b.code.all, isWhole = true)
            is TableBlock -> Place(b.key, ((if (b.ends.first) listOf(b.head) else emptyList()) + b.rows).joinToString("\n") { row -> row.joinToString(" ") { it.text } }, isWhole = true)
            else -> null
        }
    }
}
