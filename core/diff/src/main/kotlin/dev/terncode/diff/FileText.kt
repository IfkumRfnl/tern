// Whole files for the lines a patch leaves out, as T3 Code expands a diff's hunks: ported from apps/web/src/lib/diffFileContents.ts
// (splitLines, sameLine, hunkSideEnd, reproducesPatch) at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.diff

/** Both sides of one file of a patch, whole (T3 `diffFileContents`): lines without their breaks. */
class FileText private constructor(val old: List<String>, val new: List<String>) {
    /**
     * The patch's lines are where it says in these sides, and both end as far after its last hunk: otherwise the file has
     * changed since the patch was read, and lines put between its hunks would be wrong ones. Spaces do not count, since
     * `git diff -w` writes context lines of one side only.
     */
    fun fits(file: PatchFile): Boolean {
        val last = file.hunks.lastOrNull() ?: return true
        for (h in file.hunks) for (i in h.first until h.end) {
            val same = when (file.kind(i)) {
                LineKind.Added -> sameLine(file.text(i), new.getOrNull(file.newNumber(i) - 1))
                LineKind.Removed -> sameLine(file.text(i), old.getOrNull(file.oldNumber(i) - 1))
                LineKind.Same -> sameLine(file.text(i), old.getOrNull(file.oldNumber(i) - 1)) && sameLine(file.text(i), new.getOrNull(file.newNumber(i) - 1))
            }
            if (!same) return false
        }
        return old.size - sideEnd(last.oldStart, last.oldCount) == new.size - sideEnd(last.newStart, last.newCount)
    }

    companion object {
        fun of(old: String, new: String) = FileText(lines(old), lines(new))

        /** As T3 splits a file: a last line break ends the last line and makes none of its own. */
        private fun lines(s: String): List<String> = if (s.isEmpty()) emptyList() else s.removeSuffix("\n").split('\n').map { it.removeSuffix("\r") }

        private fun sameLine(patch: String, file: String?): Boolean = file != null && strip(patch) == strip(file)

        private fun strip(s: String): String = s.filterNot { it.isWhitespace() }

        /** `hunkSideEnd`: the number of a hunk's last line on one side, or of the line before it when it has none there. */
        internal fun sideEnd(start: Int, count: Int): Int = start - (if (count == 0) 0 else 1) + count
    }
}
