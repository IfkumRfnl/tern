// A comment on lines of a diff as T3 Code says it to the agent, ported at 2fe9f932 (MIT, see NOTICE):
// packages/shared/src/reviewCommentFormat.ts (range label, the block), packages/shared/src/diffExcerpt.ts (the excerpt) and
// the review-comment record of packages/shared/src/composerContextLegacy.ts.
package dev.terncode.diff

/** A comment on lines [startIndex] to [endIndex] of a file, as the parts of T3's `review-comment` record. */
class ReviewComment(
    val sectionId: String,
    val sectionTitle: String,
    val filePath: String,
    val startIndex: Int,
    val endIndex: Int,
    val rangeLabel: String,
    val text: String,
    val diff: String,
    /** What the quoted lines are written in: "diff", or a file's own language. */
    val fence: String = "diff",
) {
    /** `app.ts +3 to +5`. */
    val label: String get() = "${filePath.split('/', '\\').last()} $rangeLabel"

    companion object {
        /** Of the lines [a] to [b] of [file]: indexes count through the file's lines. */
        fun of(sectionId: String, sectionTitle: String, file: PatchFile, a: Int, b: Int, text: String): ReviewComment {
            val first = minOf(a, b)
            val last = maxOf(a, b)
            val lines = (first..last).map { excerptLine(file, it) }
            return ReviewComment(sectionId, sectionTitle, file.path, first, last, rangeLabel(lines), text.trim(), excerpt(lines))
        }

        /** [lines] of a file as it is, from line [first], as T3's "Quote" gives them: no diff, and [text] may be empty (bd8b92385). */
        fun ofFile(path: String, first: Int, lines: List<String>, text: String): ReviewComment {
            val last = first + lines.size - 1
            val name = path.split('/', '\\').last().lowercase()
            val dot = name.lastIndexOf('.')
            val fence = if (dot >= 0 && dot < name.length - 1) name.substring(dot + 1).takeUnless { l -> l.any { it.isWhitespace() || it == '`' } }?.take(64) else null
            return ReviewComment(
                "file:$path".take(255), if (text.isBlank()) "File excerpt" else "File comment", path, first - 1, last - 1,
                if (first == last) "L$first" else "L$first to L$last", text.trim(), lines.joinToString("\n"), fence ?: "text",
            )
        }

        /** T3's `formatReviewSelectedRangeLabel`: `+3`, `-2 to -4`, `7 to 9`, or how many lines. */
        fun rangeLabel(lines: List<ExcerptLine>): String {
            val one = lines.first()
            val end = lines.last()
            val from = one.new ?: one.old
            val to = end.new ?: end.old
            if (from == null || to == null || from > to) return if (lines.size == 1) "line" else "${lines.size} lines"
            val mark = marker(one.kind).trim()
            val same = if (lines.all { it.kind == one.kind } && mark.isNotEmpty()) mark else ""
            return if (from == to) "$same$from" else "$same$from to $same$to"
        }

        /** T3's `formatDiffExcerpt`: a unified diff; a run of lines that does not follow the last gets its own head. */
        fun excerpt(lines: List<ExcerptLine>): String {
            val runs = ArrayList<MutableList<ExcerptLine>>()
            var previous: ExcerptLine? = null
            for (line in lines) {
                val p = previous
                val follows = p != null && line.oldAt == p.oldAt + (if (p.old == null) 0 else 1) && line.newAt == p.newAt + (if (p.new == null) 0 else 1)
                if (runs.isEmpty() || !follows) runs.add(mutableListOf(line)) else runs.last().add(line)
                previous = line
            }
            return runs.flatMap { run ->
                val old = range(run, true)
                val new = range(run, false)
                listOf("@@ -${old.first},${old.second} +${new.first},${new.second} @@") + run.map { marker(it.kind) + it.content }
            }.joinToString("\n")
        }

        private fun range(run: List<ExcerptLine>, old: Boolean): Pair<Int, Int> {
            val count = run.count { (if (old) it.old else it.new) != null }
            val position = if (old) run[0].oldAt else run[0].newAt
            // A side with no lines names the line before the change, as unified diffs do.
            return (if (count == 0) position - 1 else position) to count
        }

        private fun marker(kind: LineKind) = when (kind) {
            LineKind.Added -> "+"
            LineKind.Removed -> "-"
            LineKind.Same -> " "
        }

        /** Line [i] with where it stands on both sides, also on the side it is not on. */
        fun excerptLine(file: PatchFile, i: Int): ExcerptLine {
            val hunk = file.hunks.first { i >= it.first && i < it.end }
            var old = hunk.oldStart
            var new = hunk.newStart
            for (j in hunk.first until i) {
                when (file.kind(j)) {
                    LineKind.Added -> new++
                    LineKind.Removed -> old++
                    LineKind.Same -> {
                        old++
                        new++
                    }
                }
            }
            val kind = file.kind(i)
            return ExcerptLine(kind, if (kind == LineKind.Added) null else file.oldNumber(i), if (kind == LineKind.Removed) null else file.newNumber(i), old, new, file.text(i).removeSuffix("\r"))
        }
    }
}

/** T3's `DiffExcerptLine`: [old] and [new] are null on the side the line is not on; [oldAt] and [newAt] are where it sits. */
data class ExcerptLine(val kind: LineKind, val old: Int?, val new: Int?, val oldAt: Int, val newAt: Int, val content: String)
