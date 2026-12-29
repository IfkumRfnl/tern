package dev.terncode.feature.thread.model

/**
 * When a message of the user is long, and what of it stands in the fold. T3 folds at 352 points of height and shows 176;
 * lines are guessed here from characters, about [WIDE] to a line on a phone, so that nothing has to be measured first.
 * What is guessed is what is shown: a link counts as its label (a quote is a few words over a long href), and the fold
 * never cuts into one, or its half would stand as raw markup.
 */
internal object LongText {
    private const val WIDE = 42
    private const val MOST = 14
    private const val SHOWN = 7

    /** The chip's mark and padding, in characters. */
    private const val CHIP = 3

    /** `[label](href)` and `![alt](src)` on one line. */
    private val LINK = Regex("""!?\[((?:\\.|[^\]\\\n])*)]\(([^)\s]*)\)""")

    fun isLong(text: String): Boolean = lines(text) > MOST

    /** The first [SHOWN] lines, cut after a word or a link, with an ellipsis. */
    fun beginning(text: String): String {
        var left = SHOWN
        val out = StringBuilder()
        for (line in text.lineSequence()) {
            val rows = rowsOf(line)
            if (rows <= left) {
                out.append(line).append('\n')
                left -= rows
                if (left == 0) break
                continue
            }
            out.append(line, 0, cut(line, left * WIDE))
            break
        }
        return out.toString().trimEnd() + "…"
    }

    private fun lines(text: String): Int = text.lineSequence().sumOf { rowsOf(it) }

    private fun rowsOf(line: String) = maxOf(1, (shownLength(line) + WIDE - 1) / WIDE)

    private fun shownLength(line: String): Int {
        var length = line.length
        for (link in LINK.findAll(line)) length += link.groupValues[1].length + CHIP - link.value.length
        return length
    }

    /** Where in [line] to stop so that about [room] characters are shown: after a word or a link when one is late enough. */
    private fun cut(line: String, room: Int): Int {
        val links = LINK.findAll(line).iterator()
        var link = if (links.hasNext()) links.next() else null
        var shown = 0
        var i = 0
        var soft = -1
        while (i < line.length) {
            if (link != null && link.range.first == i) {
                shown += link.groupValues[1].length + CHIP
                if (shown > room) break
                i = link.range.last + 1
                if (shown > room / 2) soft = i
                link = if (links.hasNext()) links.next() else null
                continue
            }
            if (shown + 1 > room) break
            if (line[i] == ' ' && shown > room / 2) soft = i
            shown++
            i++
        }
        return if (i >= line.length) line.length else if (soft >= 0) soft else i
    }
}
