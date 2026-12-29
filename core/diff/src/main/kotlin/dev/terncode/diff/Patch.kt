package dev.terncode.diff

/** What T3 sends for a range of turns (`git diff --patch`): its files in the order of the text. */
class Patch internal constructor(
    val files: List<PatchFile>, /** The machine stopped at its limit: the last file may miss lines. */ val isCut: Boolean,
    /** Patches that share it have the same files in the same places, some of them read and some not yet; null for one that came whole. */
    val listing: Any? = null,
) {
    val added: Int = files.sumOf { it.added }
    val removed: Int = files.sumOf { it.removed }
    val isEmpty: Boolean get() = files.isEmpty()

    companion object {
        val EMPTY = Patch(emptyList(), false)

        fun of(parts: List<Patch>, isCut: Boolean = false) = Patch(parts.flatMap { it.files }, isCut || parts.any { it.isCut })

        /** Files of which some are only listed ([PatchFile.listed]); see [Patch.listing]. */
        fun listed(files: List<PatchFile>, listing: Any) = Patch(files, false, listing)
    }
}

enum class FileChange { Modified, Added, Deleted, Renamed, Copied }

/** Why a file that is listed has no lines yet. */
enum class Missing { NotRead, Reading, Failed }

enum class LineKind { Same, Added, Removed }

/**
 * One file of a patch. [lines] holds where the lines stand in the text it was read from; nothing is copied before it is
 * asked for, so a patch of ten megabytes costs little more than its text.
 */
class PatchFile internal constructor(
    /** Null for a file that was not there. */
    val oldPath: String?,
    /** Null for a file that is gone. */
    val newPath: String?,
    val change: FileChange,
    /** Nothing to show line by line. */
    val isBinary: Boolean,
    /** As git writes them (`100755`), when they differ. */
    val modes: Modes?,
    val hunks: List<Hunk>,
    private val lines: PatchLines,
    /** Null when its lines are here. */
    val missing: Missing? = null,
    /** The machine cut its lines off; the counts are still of all of them. */
    val isCut: Boolean = false,
    private val counts: Pair<Int, Int>? = null,
) {
    class Modes(val old: String, val new: String)

    /** The same file as its listing counts it: a patch that was cut off has not all of the lines. */
    fun counted(added: Int, removed: Int, isCut: Boolean) = PatchFile(oldPath, newPath, change, isBinary, modes, hunks, lines, missing, isCut, added to removed)

    /** Of a listed file: how far the reading of its lines is; null: it is read, and there are none. */
    fun missing(now: Missing?) = PatchFile(oldPath, newPath, change, isBinary, modes, hunks, lines, now, isCut, counts)

    val path: String get() = newPath ?: oldPath ?: ""
    val added: Int get() = counts?.first ?: lines.added
    val removed: Int get() = counts?.second ?: lines.removed

    /** Characters of its longest line. */
    val longest: Int get() = lines.longest

    /** Lines of all hunks, one after the other. */
    val size: Int get() = lines.size

    fun kind(line: Int): LineKind = lines.kind(line)

    /** Without its sign. */
    fun text(line: Int): String = lines.text(line)

    /** 0 where the line is not in the old file. */
    fun oldNumber(line: Int): Int = lines.oldNumber(line)

    /** 0 where the line is not in the new file. */
    fun newNumber(line: Int): Int = lines.newNumber(line)

    /** The file ends with this line, without a line break. */
    fun isUnterminated(line: Int): Boolean = lines.isUnterminated(line)

    companion object {
        /** A file whose lines are not read yet, as the machine lists it. */
        fun listed(oldPath: String?, newPath: String?, change: FileChange, added: Int, removed: Int) =
            PatchFile(oldPath, newPath, change, false, null, emptyList(), PatchLines(""), Missing.NotRead, false, added to removed)
    }
}

/** [first] until [end] are its lines in the file. [section] is what git found around it: the name of a function, usually. */
class Hunk internal constructor(val first: Int, val end: Int, val oldStart: Int, val oldCount: Int, val newStart: Int, val newCount: Int, val section: String) {
    /** As git writes it, with what it found around. */
    val header: String get() = "@@ -$oldStart,$oldCount +$newStart,$newCount @@" + if (section.isEmpty()) "" else " $section"
}

/** The lines of one file as places in [source]. */
internal class PatchLines(private val source: String) {
    private var starts = IntArray(FIRST)
    private var ends = IntArray(FIRST)
    private var olds = IntArray(FIRST)
    private var news = IntArray(FIRST)
    private var kinds = ByteArray(FIRST)
    var size = 0
        private set
    var added = 0
        private set
    var removed = 0
        private set

    var longest = 0
        private set

    fun add(start: Int, end: Int, kind: LineKind, old: Int, new: Int) {
        if (size == starts.size) grow()
        starts[size] = start
        ends[size] = end
        olds[size] = old
        news[size] = new
        kinds[size] = kind.ordinal.toByte()
        size++
        longest = maxOf(longest, end - start)
        if (kind == LineKind.Added) added++
        if (kind == LineKind.Removed) removed++
    }

    fun endsWithoutBreak() {
        if (size > 0) kinds[size - 1] = (kinds[size - 1].toInt() or UNTERMINATED).toByte()
    }

    fun kind(i: Int) = KINDS[kinds[check(i)].toInt() and UNTERMINATED.inv()]
    fun text(i: Int): String = source.substring(starts[check(i)], ends[i])
    fun oldNumber(i: Int) = olds[check(i)]
    fun newNumber(i: Int) = news[check(i)]
    fun isUnterminated(i: Int) = kinds[check(i)].toInt() and UNTERMINATED != 0

    private fun check(i: Int): Int {
        if (i !in 0 until size) throw IndexOutOfBoundsException("line $i of $size")
        return i
    }

    private fun grow() {
        val next = size * 2
        starts = starts.copyOf(next)
        ends = ends.copyOf(next)
        olds = olds.copyOf(next)
        news = news.copyOf(next)
        kinds = kinds.copyOf(next)
    }

    private companion object {
        const val FIRST = 32
        const val UNTERMINATED = 4
        val KINDS = LineKind.entries
    }
}
