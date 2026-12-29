// Ported from T3 Code packages/client-runtime/src/secretRequest.ts (PASTED_SECRET_REFERENCE_FILE,
// linkPastedSecretReferences) at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.thread.model

/**
 * A key that was kept out of the chat is named in the message with the file that holds it. The bubble shows only the name,
 * as a chip; what is copied and sent keeps the path.
 */
object SecretRefs {
    private const val HREF = "t3-context://v1/secret/"
    private const val END = "never print it)"
    private val REFERENCE = Regex("\\b([A-Za-z_][A-Za-z0-9_]{0,63}) \\(saved in `[^`\\r\\n]+[\\\\/]secrets[\\\\/]files[\\\\/][0-9a-f]{32}`; read it inside commands and never print it\\)")
    private val FENCE = Regex("(?m)^ {0,3}(?:```|~~~)")

    fun isSecret(href: String) = href.startsWith(HREF)

    /** Only for the screen. */
    internal fun linked(text: String): String {
        if (END !in text) return text
        var n = 0
        return REFERENCE.replace(text) { m -> if (isPlain(text, m.range.first)) "[${m.groupValues[1].replace("_", "\\_")}]($HREF${n++})" else m.value }
    }

    /** Not in code, nor in the words of a link. */
    private fun isPlain(text: String, at: Int): Boolean {
        val line = text.substring(text.lastIndexOf('\n', at - 1) + 1, at).replace(REFERENCE, "")
        if (line.count { it == '`' } % 2 == 1 || line.lastIndexOf('[') > line.lastIndexOf(']')) return false
        return FENCE.findAll(text.substring(0, at)).count() % 2 == 0
    }
}
