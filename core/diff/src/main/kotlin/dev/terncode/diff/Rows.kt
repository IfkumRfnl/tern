package dev.terncode.diff

/** What a list of changes shows, top to bottom. */
sealed interface Row {
    /** The place of the file in the patch. */
    val file: Int

    data class Head(override val file: Int, val isOpen: Boolean) : Row

    /** [skipped] lines of the new file are not in the patch above this hunk; [hunk] is the hunk count for those after the last. */
    data class Gap(override val file: Int, val hunk: Int, val skipped: Int) : Row

    data class Line(override val file: Int, val line: Int) : Row

    /** A line that the patch left out and the whole file gave ([FileText]), at its numbers in both sides. */
    data class Context(override val file: Int, val new: Int, val old: Int) : Row

    /** Why there are no lines: a binary, a new name or mode alone, an empty file. */
    data class Note(override val file: Int, val what: NoteKind) : Row
}

enum class NoteKind { Binary, Moved, Mode, Empty, Unread, Unreadable, Cut }

/**
 * The rows of a patch with some files folded. Rows are made when they are asked for: only a number per file is kept, so a patch of
 * half a million lines costs no more than a small one. Not thread-safe; a fold makes the next list. A gap of a file whose whole
 * text is known ([withText]) can be opened ([opening]): its lines are rows then, and those after the last hunk have a gap too.
 */
class Rows private constructor(
    val patch: Patch,
    private val folded: Set<Int>,
    private val hidden: Set<Int> = emptySet(),
    private val texts: Map<Int, FileText> = emptyMap(),
    private val opened: Set<Long> = emptySet(),
) {
    private val starts = IntArray(patch.files.size + 1)

    init {
        for (i in patch.files.indices) starts[i + 1] = starts[i] + heightOf(i)
    }

    val size: Int get() = starts.last()

    fun isFolded(file: Int) = file in folded

    /** The same list with more of its files read (see [Patch.listing]): folds stay, so nothing opens or shuts under the reader. */
    fun reading(next: Patch) = Rows(next, folded, hidden, texts, opened)

    fun toggled(file: Int) = Rows(patch, if (file in folded) folded - file else folded + file, hidden, texts, opened)

    fun isHidden(file: Int) = file in hidden

    /** The same with only the files that are not in [files]; a hidden file has no rows at all. */
    fun hiding(files: Set<Int>) = if (files == hidden) this else Rows(patch, folded, files, texts, opened)

    /** The whole of [file] is known; nothing is opened by it. */
    fun withText(file: Int, text: FileText) = Rows(patch, folded, hidden, texts + (file to text), opened)

    fun text(file: Int): FileText? = texts[file]

    /** The gap above [hunk] of [file] shows its lines; one after the last hunk is [hunk] = the hunk count. Only where the text is known. */
    fun opening(file: Int, hunk: Int) = if (file !in texts) this else Rows(patch, folded, hidden, texts, opened + gapKey(file, hunk))

    /** Of a [Row.Context]. */
    fun contextText(row: Row.Context): String = texts[row.file]?.new?.getOrNull(row.new - 1).orEmpty()

    /** Where the head of [file] stands. */
    fun startOf(file: Int) = starts[file]

    fun fileAt(row: Int): Int {
        if (row !in 0 until size) throw IndexOutOfBoundsException("row $row of $size")
        var at = starts.binarySearch(row).let { if (it >= 0) it else -it - 2 }
        // Hidden files start where the next one does: the row is of the last of them, the one that has rows.
        while (starts[at + 1] == row) at++
        while (at > 0 && starts[at] > row) at--
        return at
    }

    operator fun get(row: Int): Row {
        val at = fileAt(row)
        val file = patch.files[at]
        var rest = row - starts[at]
        if (rest == 0) return Row.Head(at, at !in folded)
        rest--
        if (file.hunks.isEmpty()) return Row.Note(at, noteOf(file))
        for ((i, h) in file.hunks.withIndex()) {
            val gap = gapHeight(at, i)
            if (rest < gap) return gapRow(at, i, rest)
            rest -= gap
            val lines = h.end - h.first
            if (rest < lines) return Row.Line(at, h.first + rest)
            rest -= lines
        }
        if (rest < gapHeight(at, file.hunks.size)) return gapRow(at, file.hunks.size, rest)
        if (file.isCut) return Row.Note(at, NoteKind.Cut)
        error("row $row is not in file $at")
    }

    private fun heightOf(i: Int): Int {
        val file = patch.files[i]
        if (i in hidden) return 0
        if (i in folded) return 1
        if (file.hunks.isEmpty()) return 2
        var height = 1 + file.size + gapHeight(i, file.hunks.size) + if (file.isCut) 1 else 0
        for (h in file.hunks.indices) height += gapHeight(i, h)
        return height
    }

    /** One row that says what is not shown, or the lines when it was opened; none after the last hunk while the text is not known. */
    private fun gapHeight(file: Int, hunk: Int): Int {
        val skipped = skipped(file, hunk)
        val isOpen = skipped > 0 && gapKey(file, hunk) in opened
        if (hunk == patch.files[file].hunks.size) return if (skipped <= 0) 0 else if (isOpen) skipped else 1
        return if (isOpen) skipped else 1
    }

    private fun gapRow(file: Int, hunk: Int, at: Int): Row {
        val skipped = skipped(file, hunk)
        if (skipped <= 0 || gapKey(file, hunk) !in opened) return Row.Gap(file, hunk, skipped)
        val hunks = patch.files[file].hunks
        // Between hunks both sides are the same lines: the old number is the new one moved by what came before.
        val (newFrom, oldFrom) = if (hunk < hunks.size) {
            val h = hunks[hunk]
            (firstOf(h.newStart, h.newCount) - skipped) to (firstOf(h.oldStart, h.oldCount) - skipped)
        } else {
            val h = hunks.last()
            (FileText.sideEnd(h.newStart, h.newCount) + 1) to (FileText.sideEnd(h.oldStart, h.oldCount) + 1)
        }
        return Row.Context(file, newFrom + at, oldFrom + at)
    }

    /** Lines of the new file above [hunk] and below the one before; after the last hunk only when the text is known. */
    private fun skipped(file: Int, hunk: Int): Int {
        val hunks = patch.files[file].hunks
        if (hunk == hunks.size) {
            val text = texts[file] ?: return 0
            return maxOf(0, text.new.size - FileText.sideEnd(hunks.last().newStart, hunks.last().newCount))
        }
        val h = hunks[hunk]
        val before = hunks.getOrNull(hunk - 1)
        val end = if (before == null) 0 else FileText.sideEnd(before.newStart, before.newCount)
        return maxOf(0, firstOf(h.newStart, h.newCount) - end - 1)
    }

    private fun noteOf(file: PatchFile) = when {
        file.missing == Missing.Failed -> NoteKind.Unreadable
        file.missing != null -> NoteKind.Unread
        file.isCut -> NoteKind.Cut
        file.isBinary -> NoteKind.Binary
        file.change == FileChange.Renamed || file.change == FileChange.Copied -> NoteKind.Moved
        file.modes != null -> NoteKind.Mode
        else -> NoteKind.Empty
    }

    companion object {
        // T3 reviewModel.ts `getReviewFilePreviewState` (origin/main 678a906e): a large diff or a non-text file is not drawn at
        // first; a tap on its head draws it ("Load diff").
        private const val LARGE = 400
        private const val LARGE_CHARS = 24_000
        private val NonText = setOf(
            "png", "jpg", "jpeg", "gif", "webp", "bmp", "ico", "icns", "avif", "heic", "tif", "tiff", "mp3", "wav", "flac", "ogg", "m4a", "aac",
            "mp4", "mov", "avi", "mkv", "webm", "pdf", "zip", "gz", "tgz", "bz2", "7z", "rar", "woff", "woff2", "ttf", "otf", "eot", "wasm", "exe",
            "dll", "so", "dylib",
        )

        fun of(patch: Patch): Rows = Rows(patch, patch.files.indices.filterTo(HashSet()) { isLarge(patch.files[it]) })

        /** More than 400 lines or 24 000 characters, or a format that is not text. */
        fun isLarge(f: PatchFile): Boolean {
            if (f.path.substringAfterLast('/').substringAfterLast('.', "").lowercase() in NonText) return true
            if (f.size > LARGE || f.missing != null && f.added + f.removed > LARGE) return true
            var chars = 0
            for (i in 0 until f.size) {
                chars += f.text(i).length
                if (chars > LARGE_CHARS) return true
            }
            return false
        }

        private fun gapKey(file: Int, hunk: Int) = (file.toLong() shl Int.SIZE_BITS) or hunk.toLong()

        /** A hunk without lines of a side stands behind the line it names. */
        private fun firstOf(start: Int, count: Int) = if (count == 0) start + 1 else start
    }
}
