package dev.terncode.feature.review

import dev.terncode.diff.PatchFile
import dev.terncode.markdown.highlight.Highlight
import dev.terncode.markdown.highlight.Highlighter
import dev.terncode.markdown.highlight.Language

/** The colours of a file's lines, as T3's review highlights diffs: [runs] of a line are pairs of end and kind, in [LineText.text]. */
internal class FileColours(private val lines: Array<IntArray?>) {
    fun of(line: Int): IntArray? = lines.getOrNull(line)

    companion object {
        /** Files of more lines than this stay plain: what they cost is not worth it on a phone. */
        private const val MOST_LINES = 6_000

        /** Null: the file is plain or too long. Off the main thread; each hunk starts afresh. */
        fun of(file: PatchFile, text: (Int) -> String, lexer: Highlighter): FileColours? {
            val language = languageOf(file.path) ?: return null
            if (file.size > MOST_LINES) return null
            val out = arrayOfNulls<IntArray>(file.size)
            for (h in file.hunks) {
                if (h.end <= h.first) continue
                val source = (h.first until h.end).joinToString("\n") { text(it) }
                val colours = lexer.highlight(language, source, 0, keep = false)
                for (l in 0 until minOf(colours.lineCount, h.end - h.first)) out[h.first + l] = runsOf(colours, l, if (l + 1 < colours.lineCount) colours.lineStart(l + 1) - 1 else source.length)
            }
            return FileColours(out)
        }

        private fun runsOf(h: Highlight, line: Int, lineEnd: Int): IntArray {
            val start = h.lineStart(line)
            val out = ArrayList<Int>()
            var run = h.firstRun(line)
            while (true) {
                val end = runCatching { h.end(run) }.getOrNull() ?: break
                if (h.start(line, run) >= lineEnd && run > h.firstRun(line)) break
                out += minOf(end, lineEnd) - start
                out += h.kind(run)
                if (end >= lineEnd) break
                run++
            }
            return out.toIntArray()
        }

        /** By the file's name; null: no colours. */
        fun languageOf(path: String): Language? {
            val name = path.substringAfterLast('/').lowercase()
            // Dockerfile, Makefile, Justfile: their names are their languages.
            return if ('.' !in name) Language.of(name) else Language.of(name.substringAfterLast('.'))
        }
    }
}
