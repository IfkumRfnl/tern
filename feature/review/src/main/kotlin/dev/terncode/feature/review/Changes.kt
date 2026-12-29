package dev.terncode.feature.review

import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.terncode.diff.Patch
import dev.terncode.diff.Row
import dev.terncode.diff.Rows
import dev.terncode.diff.Words
import androidx.compose.runtime.mutableStateMapOf
import dev.terncode.markdown.highlight.Highlighter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One for every diff: it keeps what it worked out. */
private val LEXER by lazy { Highlighter(1 shl 18) }

/** What there is of the changes. */
sealed interface ChangesState {
    data object Loading : ChangesState

    /** [words] say why; trying again may help. */
    class Failed(val words: String) : ChangesState

    class Here(val patch: Patch) : ChangesState
}

/** Where the changes come from. Main thread; what it takes happens elsewhere. */
@Stable
interface ChangesSource {
    val state: StateFlow<ChangesState>

    fun load()

    /** Listed files without lines, from the one at the top on: the first [now] of [files] are looked at or next. */
    fun near(files: List<Int>, now: Int) = Unit

    /** The lines of a file that could not be read are asked for again. */
    fun again(file: Int) = Unit
}

/** The files folded or opened by hand, by path, kept while the app runs (T3 `reviewExpandedFileIds`, per thread and section). Main thread. */
@Stable
class FileFolds {
    internal val open = HashMap<String, Boolean>()
}

/** One patch on screen: what is folded and how far it is moved sideways. Main thread. */
@Stable
internal class ChangesModel(patch: Patch, private val scope: CoroutineScope? = null, private val folds: FileFolds? = null) {
    var rows by mutableStateOf(Rows.of(patch).let { r -> folds?.let { f -> r.kept(f) } ?: r })
        private set
    val patch: Patch get() = rows.patch
    private val words = HashMap<Int, Words>()

    /** Syntax colours of the files that were shown, as they come. */
    private val colours = mutableStateMapOf<Int, FileColours>()
    private val asked = HashSet<Int>()

    /**
     * More files of the same listing were read. Gives where the row [top] stands now when files above it grew, else null: rows
     * that grow below or at the top move nothing.
     */
    fun take(next: Patch, top: Int): Int? {
        val before = rows
        if (next === before.patch) return null
        val file = if (top in 0 until before.size) before.fileAt(top) else -1
        rows = before.reading(next)
        longest = longestOf(next)
        for (i in next.files.indices) if (next.files[i] !== before.patch.files[i]) {
            asked.remove(i)
            words.remove(i)
        }
        if (file < 0 || rows.startOf(file) == before.startOf(file)) return null
        return rows.startOf(file) + top - before.startOf(file)
    }

    /** The open files without lines from the row [first] on, at most [most], and how many of them the rows until [last] or the [ahead] files after them are. */
    fun missing(first: Int, last: Int, ahead: Int, most: Int): Pair<List<Int>, Int> {
        val rows = rows
        if (rows.size == 0) return emptyList<Int>() to 0
        val from = rows.fileAt(first.coerceIn(0, rows.size - 1))
        val until = rows.fileAt(last.coerceIn(0, rows.size - 1))
        val found = ArrayList<Int>()
        var now = 0
        var after = 0
        for (i in from until rows.patch.files.size) {
            if (found.size == most) break
            if (rows.isHidden(i)) continue
            if (i > until) after++
            if (rows.isFolded(i) || rows.patch.files[i].missing != dev.terncode.diff.Missing.NotRead) continue
            found += i
            if (after <= ahead) now = found.size
        }
        return found to now
    }

    fun hide(files: Set<Int>) {
        rows = rows.hiding(files)
    }

    /** Null until they are worked out, off the main thread, for the files that are looked at. */
    fun colours(file: Int): FileColours? {
        colours[file]?.let { return it }
        val s = scope ?: return null
        if (patch.files[file].missing == null && asked.add(file)) s.launch {
            val f = patch.files[file]
            val done = withContext(Dispatchers.Default) { FileColours.of(f, { LineText.of(f.text(it), dev.terncode.diff.Stretch.NONE).text }, LEXER) }
            if (done != null && patch.files[file] === f) colours[file] = done
        }
        return null
    }

    /** Columns of the longest line. */
    var longest by androidx.compose.runtime.mutableIntStateOf(longestOf(patch))
        private set

    private fun longestOf(p: Patch) = minOf(LineText.MOST, p.files.maxOfOrNull { it.longest } ?: 0)
    var reach = 0f

    /** Of the list, for wrapping lines. */
    var width by mutableFloatStateOf(0f)
    var x by mutableFloatStateOf(0f)
        private set
    val sideways = ScrollableState { delta ->
        val to = (x + delta).coerceIn(0f, maxOf(0f, reach))
        (to - x).also { x = to }
    }

    fun toggle(file: Int) {
        rows = rows.toggled(file)
        folds?.open?.set(patch.files[file].path, !rows.isFolded(file))
    }

    fun line(file: Int, line: Int): LineText {
        val f = patch.files[file]
        return LineText.of(f.text(line), words.getOrPut(file) { Words(f) }.of(line))
    }

    /** Files whose whole text is being read. */
    private val reading = mutableStateMapOf<Int, Unit>()

    /** The lines of a gap, from the whole file that [read] gives (null: it did not come, and [read] said why). */
    fun expand(file: Int, hunk: Int, read: suspend (dev.terncode.diff.PatchFile) -> dev.terncode.diff.FileText?) {
        if (rows.text(file) != null) return run { rows = rows.opening(file, hunk) }
        val s = scope ?: return
        if (reading.put(file, Unit) != null) return
        s.launch {
            try {
                val text = read(patch.files[file]) ?: return@launch
                rows = rows.withText(file, text).opening(file, hunk)
            } finally {
                reading.remove(file)
            }
        }
    }

    fun isReading(file: Int): Boolean = reading.containsKey(file)
}

private const val CONTEXT = 0x8000_0000L

/**
 * The same row under another place when something above it is folded. Of the rows that the list was made with, never of the model's
 * newest: the list asks for all its keys again before it is composed anew, and after a fold there are fewer rows than it counts.
 */
internal fun Rows.keyOf(row: Int): Long = when (val r = this[row]) {
    is Row.Head -> key(r.file, 0)
    is Row.Note -> key(r.file, 1)
    is Row.Gap -> key(r.file, 2 + r.hunk * 2)
    is Row.Line -> key(r.file, 3 + r.line * 2)
    // Above every part of the others: a line of a file numbers below two to the thirty-first.
    is Row.Context -> (r.file.toLong() shl Int.SIZE_BITS) or (CONTEXT + r.new)
}

private fun key(file: Int, part: Int) = (file.toLong() shl Int.SIZE_BITS) or part.toLong()

/** A line as it is drawn: tabs as spaces, the stretch that differs in columns. */
internal class LineText(val text: String, val from: Int, val to: Int, val isCut: Boolean) {
    /** Every character fills one cell of the code font. */
    val isCells: Boolean = text.all { it in ' '..'~' }

    companion object {
        /** Of a longer line the start is shown. */
        const val MOST = 4_000
        private const val TAB = 2

        fun of(line: String, words: dev.terncode.diff.Stretch): LineText {
            val source = line.removeSuffix("\r")
            val end = minOf(source.length, MOST)
            val isCut = end < source.length
            if (source.indexOf('\t') !in 0 until end) return LineText(source.substring(0, end), minOf(words.from, end), minOf(words.to, end), isCut)
            val out = StringBuilder(end + 16)
            var from = 0
            var to = 0
            for (i in 0 until end) {
                if (i == words.from) from = out.length
                if (i == words.to) to = out.length
                if (source[i] == '\t') repeat(TAB - out.length % TAB) { out.append(' ') } else out.append(source[i])
            }
            if (words.to >= end) to = if (words.isEmpty) 0 else out.length
            return LineText(out.toString(), from, to, isCut)
        }
    }
}

/** The files of these rows as [folds] last left them. */
private fun Rows.kept(folds: FileFolds): Rows = patch.files.indices.fold(this) { r, i ->
    val open = folds.open[patch.files[i].path]
    if (open == null || open != r.isFolded(i)) r else r.toggled(i)
}
