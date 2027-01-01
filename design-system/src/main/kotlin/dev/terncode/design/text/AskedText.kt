// Ported from T3 Code packages/client-runtime/src/state/threadRequests.ts (UNDRAWN, isInsideEmoji, scanApprovalText,
// approvalTextParts) at 7a93e6fa (MIT, see NOTICE).
package dev.terncode.design.text

/** One piece of what a request asks; [named] pieces stand for characters that a screen would not draw. */
data class AskedPart(val text: String, val named: Boolean = false)

/** What a request shows of its text: [head], and where it was cut in the middle [hidden] characters and then [tail]. */
class AskedText(val head: String, val hidden: Int = 0, val tail: String = "") {
    companion object {
        /** More than this many characters are cut in the middle; the end is always there. */
        const val LONGEST = 100_000
        private const val TAIL = 4_000

        fun of(text: String): AskedText {
            if (text.length <= LONGEST) return AskedText(text)
            val head = LONGEST - TAIL
            val to = if (splits(text, head)) head - 1 else head
            val tail = text.length - TAIL
            val from = if (splits(text, tail)) tail + 1 else tail
            return AskedText(text.substring(0, to), from - to, text.substring(from))
        }

        private fun splits(s: String, at: Int) = Character.isLowSurrogate(s[at]) && Character.isHighSurrogate(s[at - 1])

        /** [text] with each character that a screen would not draw replaced by its name. */
        fun parts(text: String): List<AskedPart> {
            val out = ArrayList<AskedPart>()
            val names = StringBuilder()
            var from = 0
            var i = 0
            while (i < text.length) {
                val c = text.codePointAt(i)
                val next = i + Character.charCount(c)
                if (isUndrawn(c) && !isInsideEmoji(text, i, c)) {
                    if (i > from) {
                        if (names.isNotEmpty()) out += AskedPart(names.toString(), true)
                        names.setLength(0)
                        out += AskedPart(text.substring(from, i))
                    }
                    names.append(name(c))
                    from = next
                }
                i = next
            }
            if (names.isNotEmpty()) out += AskedPart(names.toString(), true)
            if (from < text.length) out += AskedPart(text.substring(from))
            return out
        }

        private fun name(c: Int): String = when (c) {
            '\r'.code -> "\\r"
            0x08 -> "\\b"
            0x1b -> "\\e"
            else -> "U+%04X".format(c)
        }

        /** A line feed and a tab draw as themselves. */
        private fun isUndrawn(c: Int): Boolean = when (Character.getType(c).toByte()) {
            Character.CONTROL -> c != '\n'.code && c != '\t'.code
            Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR, Character.FORMAT -> true
            else -> Ignorable.any { c in it }
        }

        /** Unicode's Default_Ignorable_Code_Point, as far as it is not FORMAT. */
        private val Ignorable = listOf(
            0x34F..0x34F, 0x115F..0x1160, 0x17B4..0x17B5, 0x180B..0x180F, 0x2065..0x2065, 0x3164..0x3164, 0xFE00..0xFE0F, 0xFFA0..0xFFA0,
            0xFFF0..0xFFF8, 0xE0000..0xE0FFF,
        )

        /** A joiner between two emoji, or a selector after one or in a keycap. */
        private fun isInsideEmoji(s: String, at: Int, c: Int): Boolean {
            if (c != JOINER && c != EMOJI_SELECTOR && c != TEXT_SELECTOR || at == 0) return false
            val before = s.codePointBefore(at)
            val after = if (at + 1 < s.length) s.codePointAt(at + 1) else -1
            if (c != JOINER) return isPicture(before) || c == EMOJI_SELECTOR && isKeycap(before) && after == KEYCAP
            return isPicture(after) && (isPicture(before) || before == EMOJI_SELECTOR || before in SkinTones)
        }

        private fun isKeycap(c: Int) = c in '0'.code..'9'.code || c == '#'.code || c == '*'.code

        /** The blocks that hold emoji; Android has no property for them that the tests have too. */
        private fun isPicture(c: Int) = c !in SkinTones && (c in 0x1F000..0x1FAFF || c in 0x2190..0x2BFF || c == 0x203C || c == 0x2049 || c == 0x2122 || c == 0x2139 || c == 0xA9 || c == 0xAE)

        private val SkinTones = 0x1F3FB..0x1F3FF
        private const val JOINER = 0x200D
        private const val TEXT_SELECTOR = 0xFE0E
        private const val EMOJI_SELECTOR = 0xFE0F
        private const val KEYCAP = 0x20E3
    }
}
