package dev.terncode.design.text

/**
 * Is a text drawn as what it is? Asked before an inbox row offers Allow beside a command. Not plain: control characters,
 * invisible and direction-changing characters, combining marks, spaces other than the space bar's, right-to-left letters
 * (drawn in another order than they run) and letters that draw nothing.
 */
object PlainText {
    /** [s] on one drawn line: no line breaks or tabs either, and no space at the ends. Empty shows nothing. */
    fun lineShowsItself(s: String): Boolean = s.isNotEmpty() && s.first() != ' ' && s.last() != ' ' && allPlain(s)

    fun isPlain(c: Int): Boolean = when (Character.getType(c).toByte()) {
        Character.CONTROL, Character.FORMAT, Character.SURROGATE, Character.PRIVATE_USE, Character.UNASSIGNED,
        Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR, Character.NON_SPACING_MARK, Character.ENCLOSING_MARK,
        -> false
        Character.SPACE_SEPARATOR -> c == ' '.code
        else -> !rightToLeft(c) && c !in Blank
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
}
