package dev.terncode.design.text

/**
 * Is a text drawn as what it is? Asked before a command may be allowed without a closer look (inbox rows and request
 * cards). Not plain: control characters, invisible and direction-changing characters, combining marks, spaces other
 * than the space bar's, right-to-left letters (drawn in another order than they run) and letters that draw nothing.
 */
object PlainText {
    /** [s] on one drawn line: no line breaks or tabs either, and no space at the ends. Empty shows nothing. */
    fun lineShowsItself(s: String): Boolean = s.isNotEmpty() && s.first() != ' ' && s.last() != ' ' && allPlain(s)

    /** [s] on as many lines as it has: each line is plain and ends where it seems to end. */
    fun linesShowThemselves(s: String): Boolean {
        if (s.isBlank() || s.first() == ' ' || s.first() == '\n' || s.last() == '\n') return false
        return s.split('\n').all { it.isEmpty() || (it.last() != ' ' && allPlain(it)) }
    }

    fun isPlain(c: Int): Boolean = when (Character.getType(c).toByte()) {
        Character.CONTROL, Character.FORMAT, Character.SURROGATE, Character.PRIVATE_USE, Character.UNASSIGNED,
        Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR, Character.NON_SPACING_MARK, Character.ENCLOSING_MARK,
        -> false
        Character.SPACE_SEPARATOR -> c == ' '.code
        else -> !rightToLeft(c) && c !in Blank
    }

    /** One piece of a text; [named] pieces stand for characters that are not plain. */
    data class Part(val text: String, val named: Boolean = false)

    /** [line] with each character that is not plain replaced by its name, and spaces at the end made visible. */
    fun parts(line: String): List<Part> {
        val out = ArrayList<Part>()
        val run = StringBuilder()
        var named = false
        val end = line.trimEnd(' ').length
        var i = 0
        while (i < line.length) {
            val c = line.codePointAt(i)
            val odd = i >= end || !isPlain(c)
            if (odd != named && run.isNotEmpty()) {
                out += Part(run.toString(), named)
                run.setLength(0)
            }
            named = odd
            if (odd) run.append(name(c)) else run.appendCodePoint(c)
            i += Character.charCount(c)
        }
        if (run.isNotEmpty()) out += Part(run.toString(), named)
        return out
    }

    private fun name(c: Int): String = when (c) {
        '\t'.code -> "\\t"
        '\r'.code -> "\\r"
        0x08 -> "\\b"
        0x1b -> "\\e"
        ' '.code -> OPEN_BOX
        else -> "U+%04X".format(c)
    }

    private fun allPlain(s: String): Boolean {
        var i = 0
        while (i < s.length) {
            val c = s.codePointAt(i)
            if (!isPlain(c)) return false
            i += Character.charCount(c)
        }
        return true
    }

    private fun rightToLeft(c: Int): Boolean = when (Character.getDirectionality(c)) {
        Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC,
        Character.DIRECTIONALITY_ARABIC_NUMBER,
        -> true
        else -> false
    }

    /** Hangul fillers and the braille blank. */
    private val Blank = setOf(0x115F, 0x1160, 0x3164, 0xFFA0, 0x2800)

    /** Stands for a space at the end of a line. */
    private const val OPEN_BOX = "␣"
}
