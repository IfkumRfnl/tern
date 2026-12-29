package dev.terncode.spike.s4

internal const val CHUNK_LINES = 40

/** Where parsing can restart: everything before [offset] is final. [lang] is set when that point is inside a fence. */
internal class Mark(val count: Int, val offset: Int, val lang: String?, val chunk: Int, val fence: Int) {
    companion object { val START = Mark(0, 0, null, 0, 0) }
}

/**
 * Small block splitter: paragraphs, headings, list items, quotes, tables, fences (cut into [chunkLines]).
 *
 * Text only ever grows at the end, and a construct that has started never changes its kind when characters are
 * appended, so only the last construct can still change. [mark] points at its start (or, in a long fence, at the
 * start of its last chunk).
 */
internal class Splitter(private val chunkLines: Int = CHUNK_LINES, private val groupBase: Int = 0) {
    var mark = Mark.START
        private set
    private var src = ""
    private var pos = 0

    /** Appends blocks to [out], which must hold exactly `from.count` blocks. */
    fun parse(text: String, from: Mark, out: MutableList<Block>) {
        src = text
        pos = from.offset
        mark = from
        if (from.lang != null) code(from.lang, from.chunk, from.fence, out)
        while (pos < src.length) {
            val eol = eol(pos)
            if (isBlank(pos, eol)) {
                pos = next(eol)
            } else {
                mark = Mark(out.size, pos, null, 0, 0)
                construct(eol, out)
            }
        }
    }

    private fun construct(eol: Int, out: MutableList<Block>) {
        val c = src[pos]
        when {
            src.startsWith("```", pos) -> {
                val fence = pos
                val lang = src.substring(pos + 3, eol).trim()
                pos = next(eol)
                code(lang, 0, fence, out)
            }
            isHeading(pos) -> heading(eol, out)
            c == '|' -> table(out)
            c == '>' -> {
                out += TextBlock(Role.BODY, parseInline(src.substring(pos + 1, eol).trim()), "│")
                pos = next(eol)
            }
            listMarker(pos) > 0 -> listItem(out)
            else -> paragraph(out)
        }
    }

    private fun heading(eol: Int, out: MutableList<Block>) {
        var level = 0
        while (src[pos + level] == '#') level++
        val text = parseInline(src.substring(pos + level, eol).trim())
        out += TextBlock(if (level == 1) Role.H1 else Role.H2, text)
        pos = next(eol)
    }

    private fun table(out: MutableList<Block>) {
        val rows = ArrayList<List<RichText>>()
        while (pos < src.length && src[pos] == '|') {
            val eol = eol(pos)
            val line = src.substring(pos, eol)
            if (!line.startsWith("|-")) rows += line.trim('|', ' ').split('|').map { parseInline(it.trim()) }
            pos = next(eol)
        }
        if (rows.isNotEmpty()) out += TableBlock(rows)
    }

    private fun listItem(out: MutableList<Block>) {
        val m = listMarker(pos)
        val marker = if (src[pos].isDigit()) src.substring(pos, pos + m).trim() else "•"
        val from = pos + m
        var end = eol(pos)
        pos = next(end)
        while (pos < src.length && src[pos] == ' ') {
            val e = eol(pos)
            if (isBlank(pos, e)) break
            end = e
            pos = next(e)
        }
        out += TextBlock(Role.BODY, parseInline(src.substring(minOf(from, end), end)), marker)
    }

    private fun paragraph(out: MutableList<Block>) {
        val from = pos
        var end = eol(pos)
        pos = next(end)
        while (pos < src.length) {
            val e = eol(pos)
            if (isBlank(pos, e) || startsConstruct(pos)) break
            end = e
            pos = next(e)
        }
        out += TextBlock(Role.BODY, parseInline(src.substring(from, end)))
    }

    private fun code(lang: String, firstChunk: Int, fence: Int, out: MutableList<Block>) {
        var chunk = firstChunk
        var from = pos
        var end = pos
        var lines = 0
        while (pos < src.length) {
            val e = eol(pos)
            if (src.startsWith("```", pos)) {
                pos = next(e)
                break
            }
            if (lines == chunkLines) {
                out += chunk(from, end, lang, chunk, fence, last = false)
                chunk++
                // An unfinished line may still turn into the closing fence, so it is not a safe restart point.
                if (e < src.length) mark = Mark(out.size, pos, lang, chunk, fence)
                from = pos
                lines = 0
            }
            lines++
            end = e
            pos = next(e)
        }
        out += chunk(from, end, lang, chunk, fence, last = true)
    }

    private fun chunk(from: Int, end: Int, lang: String, index: Int, fence: Int, last: Boolean): CodeBlock {
        val text = src.substring(from, maxOf(from, end))
        var lines = 1
        var cols = 0
        var at = 0
        while (true) {
            val e = text.indexOf('\n', at)
            cols = maxOf(cols, (if (e < 0) text.length else e) - at)
            if (e < 0) break
            lines++
            at = e + 1
        }
        val marks = if (lang == "diff") diffMarks(text, lines) else null
        return CodeBlock(groupBase + fence, RichText(text, lexCode(text, lang)), lines, cols, index == 0, last, marks)
    }

    private fun diffMarks(text: String, lines: Int): ByteArray {
        val out = ByteArray(lines)
        var at = 0
        for (i in 0 until lines) {
            val c = if (at < text.length) text[at] else ' '
            out[i] = if (c == '+') 1 else if (c == '-') 2 else 0
            at = text.indexOf('\n', at) + 1
        }
        return out
    }

    private fun startsConstruct(at: Int): Boolean =
        src.startsWith("```", at) || src[at] == '|' || src[at] == '>' || isHeading(at) || listMarker(at) > 0

    private fun isHeading(at: Int): Boolean {
        var i = at
        while (i < src.length && src[i] == '#') i++
        return i > at && i < src.length && src[i] == ' '
    }

    /** Length of "- ", "* " or "12. " at [at], 0 when there is none. */
    private fun listMarker(at: Int): Int {
        var i = at
        while (i < src.length && src[i].isDigit()) i++
        if (i == at) return if ((src[at] == '-' || src[at] == '*') && src.startsWith(" ", at + 1)) 2 else 0
        return if (src.startsWith(". ", i)) i + 2 - at else 0
    }

    private fun eol(at: Int): Int = src.indexOf('\n', at).let { if (it < 0) src.length else it }

    private fun next(eol: Int) = minOf(eol + 1, src.length)

    private fun isBlank(from: Int, to: Int): Boolean {
        for (i in from until to) if (src[i] != ' ') return false
        return true
    }
}

/** Turns the whole text of each update into blocks; unchanged blocks keep their identity. */
internal interface StreamParser {
    fun update(text: String): List<Block>
}

/** Parses everything again, then reuses the previous object for each block that came out equal. */
internal class FullParser(private val chunkLines: Int) : StreamParser {
    private var old: List<Block> = emptyList()

    override fun update(text: String): List<Block> {
        val out = ArrayList<Block>(old.size + 4)
        Splitter(chunkLines).parse(text, Mark.START, out)
        for (i in 0 until minOf(out.size, old.size)) if (out[i] == old[i]) out[i] = old[i]
        old = out
        return out
    }
}

/** Parses from the last restart point when the new text extends the old one. */
internal class TailParser(chunkLines: Int) : StreamParser {
    private val splitter = Splitter(chunkLines)
    private val blocks = ArrayList<Block>()
    private var old = ""

    override fun update(text: String): List<Block> {
        val from = if (text.startsWith(old)) splitter.mark else Mark.START
        while (blocks.size > from.count) blocks.removeAt(blocks.size - 1)
        splitter.parse(text, from, blocks)
        old = text
        return ArrayList(blocks)
    }
}
