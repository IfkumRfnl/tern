// Ported from T3 Code packages/shared/src/codexQuestionBlocks.ts (`blankCodexQuestionFences`) at bd8b92385, MIT, see NOTICE.
package dev.terncode.feature.thread.model

/** Codex ends a reply with `:::question_for_user{…}`, the question and `:::`; those two lines are not for reading. */
internal object CodexQuestions {
    /** [text] with the two lines as spaces, so every place in it stays. Only a reply whose last line is `:::` is looked into. */
    fun blank(text: String): String {
        var end = text.length
        while (end > 0 && text[end - 1].isWhitespace()) end--
        val closer = end - CLOSER.length
        if (closer < 0 || !text.startsWith(CLOSER, closer)) return text
        val opener = text.lastIndexOf(OPENER, closer)
        if (opener < 0 || (opener > 0 && text[opener - 1] != '\n')) return text
        val openerEnd = text.indexOf('\n', opener)
        // Another container's line in between: the last `:::` closes that one.
        if (text.indexOf(CLOSER, openerEnd) != closer) return text
        if (!REST.matches(text.substring(opener + OPENER.length, openerEnd)) || endsInCode(text.substring(0, opener))) return text
        return text.substring(0, opener) + " ".repeat(openerEnd - opener) + text.substring(openerEnd, closer + 1) + "   " + text.substring(end)
    }

    private fun endsInCode(text: String): Boolean {
        var open: String? = null
        for (m in FENCE.findAll(text)) {
            val (marker, info) = m.destructured
            val now = open
            if (now == null) {
                if (marker[0] == '~' || '`' !in info) open = marker
            } else if (marker[0] == now[0] && marker.length >= now.length && info.isBlank()) open = null
        }
        return open != null
    }

    private const val OPENER = ":::question_for_user"
    private const val CLOSER = "\n:::"
    private val REST = Regex("""(?:\{[^{}\n]*\})?[ \t\r]*""")
    private val FENCE = Regex("""(?m)^ {0,3}(`{3,}|~{3,})(.*)$""")
}
