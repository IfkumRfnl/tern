package dev.terncode.feature.thread.model

enum class DiffKind { Same, Added, Removed, Hunk }

/** One line of a patch. [number] is 0 where there is none; [from] until [to] of [text] are the words that differ. */
class DiffLine(val kind: DiffKind, val number: Int, val text: String, val from: Int = 0, val to: Int = 0)

/** `diffHtml` of the prototype: a unified diff as the lines that are drawn. File headers are left out. */
fun diffLines(source: String): List<DiffLine> = DiffReader(source.split('\n')).read()

/** Lines that are added and removed; file headers are neither. */
fun diffCounts(source: String): Pair<Int, Int> {
    val lines = source.split('\n')
    val heads = Heads(lines)
    var added = 0
    var removed = 0
    for ((i, line) in lines.withIndex()) {
        if (heads.isHead(i)) continue
        if (line.startsWith('+')) added++ else if (line.startsWith('-')) removed++
    }
    return added to removed
}

/**
 * Which lines are the head of a file and not its content. What agents write is not always what its `@@` lines say, so nothing is
 * counted: `---` is a head before the first line of content, or with `+++` and `@@` right behind it. A removed `-- comment` is neither.
 */
private class Heads(private val lines: List<String>) {
    private val content = lines.indexOfFirst { it.startsWith("@@") || (it.isNotEmpty() && it[0] in "+- " && !it.startsWith(OLD_FILE) && !it.startsWith(NEW_FILE)) }
        .let { if (it < 0) lines.size else it }

    private fun isOld(i: Int) = lines[i].startsWith(OLD_FILE) &&
        (i < content || (lines.getOrNull(i + 1)?.startsWith(NEW_FILE) == true && lines.getOrNull(i + 2)?.startsWith("@@") == true))

    fun isHead(i: Int): Boolean {
        val line = lines[i]
        return when {
            line.startsWith(OLD_FILE) -> isOld(i)
            line.startsWith(NEW_FILE) -> i < content || (i > 0 && isOld(i - 1))
            else -> line.startsWith("diff --git ") || line.startsWith("index ") || line.startsWith("\\ No newline")
        }
    }
}

private const val NEW_FILE = "+++ "
private const val OLD_FILE = "--- "

private class DiffReader(private val lines: List<String>) {
    private val out = ArrayList<DiffLine>(lines.size)
    private val heads = Heads(lines)
    private var old = 1
    private var new = 1
    private var at = 0

    fun read(): List<DiffLine> {
        while (at < lines.size) {
            val line = lines[at]
            when {
                line.startsWith("@@") -> hunk(line)
                heads.isHead(at) -> at++
                line.startsWith('-') -> change()
                line.startsWith('+') -> add(line.drop(1), 0, 0)
                else -> same(line)
            }
        }
        return out
    }

    private fun hunk(line: String) {
        HUNK.find(line)?.let {
            old = it.groupValues[1].toIntOrNull() ?: old
            new = it.groupValues[2].toIntOrNull() ?: new
        }
        val name = line.replace(MARK, "")
        out += DiffLine(DiffKind.Hunk, 0, name.ifEmpty { line })
        at++
    }

    private fun same(line: String) {
        out += DiffLine(DiffKind.Same, new, if (line.startsWith(' ')) line.drop(1) else line)
        old++
        new++
        at++
    }

    private fun add(text: String, from: Int, to: Int) {
        out += DiffLine(DiffKind.Added, new++, text, from, to)
        at++
    }

    /** A run of removed lines and the added ones after it: paired line by line for the words that differ. */
    private fun change() {
        val removedAt = at
        var addedAt = at
        while (addedAt < lines.size && lines[addedAt].startsWith('-') && !heads.isHead(addedAt)) addedAt++
        var end = addedAt
        while (end < lines.size && lines[end].startsWith('+') && !heads.isHead(end)) end++
        val words = (removedAt until addedAt).map { i ->
            val partner = addedAt + (i - removedAt)
            if (partner < end) changedWords(lines[i].substring(1), lines[partner].substring(1)) else null
        }
        for (i in removedAt until addedAt) {
            val w = words[i - removedAt]
            out += DiffLine(DiffKind.Removed, old++, lines[i].substring(1), w?.from ?: 0, w?.oldTo ?: 0)
        }
        at = addedAt
        while (at < end) {
            val w = words.getOrNull(at - addedAt)
            add(lines[at].substring(1), w?.from ?: 0, w?.newTo ?: 0)
        }
    }

    private companion object {
        val HUNK = Regex("""-(\d+).*?\+(\d+)""")
        val MARK = Regex("^@@[^@]*@@ ?")
    }
}

internal class ChangedWords(val from: Int, val oldTo: Int, val newTo: Int)

/** `words`: the stretch that differs, in whole words. Null when less than a third of the line stays the same. */
internal fun changedWords(old: String, new: String): ChangedWords? {
    var start = 0
    val shortest = minOf(old.length, new.length)
    while (start < shortest && old[start] == new[start]) start++
    start = wordStart(old, new, start)
    var tail = 0
    while (tail < shortest - start && old[old.length - 1 - tail] == new[new.length - 1 - tail]) tail++
    tail = wordTail(old, new, tail)
    val same = ink(old, 0, start) + ink(old, old.length - tail, old.length)
    val longest = maxOf(old.trim().length, new.trim().length)
    if (same * 10 < longest * 3) return null
    return ChangedWords(start, old.length - tail, new.length - tail)
}

private fun isWord(c: Char) = c == '_' || c.isLetterOrDigit()

/** Back to where a word begins in both. */
private fun wordStart(old: String, new: String, from: Int): Int {
    var at = from
    while (at > 0 && isWord(old[at - 1]) && ((at < old.length && isWord(old[at])) || (at < new.length && isWord(new[at])))) at--
    return at
}

private fun wordTail(old: String, new: String, from: Int): Int {
    var tail = from
    while (tail > 0 && isWord(old[old.length - tail]) && (isWordBefore(old, tail) || isWordBefore(new, tail))) tail--
    return tail
}

private fun isWordBefore(text: String, tail: Int) = text.length - tail - 1 >= 0 && isWord(text[text.length - tail - 1])

private fun ink(text: String, from: Int, to: Int): Int = text.substring(from, to).trim().length
