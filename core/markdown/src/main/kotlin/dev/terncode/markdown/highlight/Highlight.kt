package dev.terncode.markdown.highlight

/**
 * What a run of code is. The groups are the token types of the official client's highlighter (@pierre/highlights) that
 * its themes give different colours, see [Inks].
 */
object Token {
    const val PLAIN = 0
    /** Also `#include`, and `${` around a template's code. */
    const val KEYWORD = 1
    const val STRING = 2
    const val NUMBER = 3
    /** `null`, `nil`, `None`, and names in capitals. */
    const val CONSTANT = 4
    const val COMMENT = 5
    const val FUNCTION = 6
    const val TYPE = 7
    /** A name after a dot, a key. */
    const val PROPERTY = 8
    const val TAG = 9
    const val ATTRIBUTE = 10
    const val ADDED = 11
    const val REMOVED = 12
    const val HUNK = 13
    /** Any other name. */
    const val VARIABLE = 14
    /** Brackets and `.,;:`, dimmed. */
    const val PUNCTUATION = 15
    /** Signs such as `=` and `&&`, and words that are operators: `is`, `as`, `and`. */
    const val OPERATOR = 16
    /** Namespaces, labels and lifetimes, `this` and `self`. */
    const val SPECIAL = 17
    /** `\n` in a string. */
    const val ESCAPE = 18
    const val REGEX = 19
    /** `true` and `false`. */
    const val BOOLEAN = 20
    /** Options on a command line, as `--git` in a diff's header. */
    const val PARAMETER = 21
    const val COUNT = 22
}

/**
 * Colours of one piece of code. Every run is inside one line, so it can be handed to `drawTextRun`; the runs of a line
 * cover it from its start to its end without holes (a line break belongs to no run).
 */
class Highlight internal constructor(
    private val lineStarts: IntArray,
    private val lineRuns: IntArray,
    private val runs: IntArray,
    /** To go on with, where the next piece of the same code begins. */
    val state: Int,
) {
    val lineCount: Int get() = lineStarts.size
    fun lineStart(line: Int): Int = lineStarts[line]

    /** The runs of [line] are from this index up to that of the next line. */
    fun firstRun(line: Int): Int = lineRuns[line]
    fun start(line: Int, run: Int): Int = if (run == lineRuns[line]) lineStarts[line] else runs[(run - 1) * 2]
    fun end(run: Int): Int = runs[run * 2]
    fun kind(run: Int): Int = runs[run * 2 + 1]
}

/** Collects runs. Space has no ink, so it joins the run before it, or the one after it at the start of a line. */
internal class Runs {
    private var items = IntArray(256)
    private var size = 0
    private var lineFrom = 0
    private var last = 0
    private var blankLine = true

    val count: Int get() = size / 2

    fun clear() { size = 0 }

    /** The next runs are on a line that begins at [start]. */
    fun line(start: Int) {
        lineFrom = size
        last = start
        blankLine = true
    }

    /** The run from the end of the one before to [end]. Does nothing when that is empty. */
    fun add(end: Int, kind: Int) {
        if (end <= last) return
        last = end
        if (size > lineFrom && (blankLine || items[size - 1] == kind)) {
            items[size - 2] = end
            items[size - 1] = kind
        } else {
            push(end, kind)
        }
        blankLine = false
    }

    fun space(end: Int) {
        if (end <= last) return
        last = end
        if (size > lineFrom) items[size - 2] = end else push(end, Token.PLAIN)
    }

    private fun push(end: Int, kind: Int) {
        if (size + 2 > items.size) items = items.copyOf(items.size * 2)
        items[size++] = end
        items[size++] = kind
    }

    fun toArray(): IntArray = items.copyOf(size)
}
