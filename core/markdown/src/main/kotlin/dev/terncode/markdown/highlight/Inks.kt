package dev.terncode.markdown.highlight

/**
 * The official client's code colours, by [Token] kind, as ARGB: its themes pierre-dark and pierre-light, resolved per
 * token type (apps/mobile/src/lib/highlights.generated.ts at ec4afc4a9, MIT, see NOTICE; the token types are those of
 * @pierre/highlights 0.5.0, dist/token-types.js). 0: the text's own colour. A message's code has other colours in the
 * languages its Markdown view knows ([chat]).
 */
object Inks {
    fun of(kind: Int, dark: Boolean): Int {
        val inks = if (dark) DARK else LIGHT
        return if (kind in inks.indices) inks[kind] else 0
    }

    /** The colours of code in a message: `syntaxColors` of T3 Code apps/mobile/src/native/EnrichedMarkdownText.tsx at cc4b68b98 (MIT, see NOTICE). */
    fun chat(kind: Int, dark: Boolean): Int {
        val inks = if (dark) CHAT_DARK else CHAT_LIGHT
        return if (kind in inks.indices) inks[kind] else 0
    }

    /** Whether the official app's Markdown view colours this fence itself; it leaves the others to the colours of its files. */
    fun isChats(fence: String): Boolean = fence.lowercase() in CHATS

    private val CHATS = (
        "bash sh shell zsh c cc cpp cxx c++ cs csharp css go golang html java js javascript json jsx md markdown php py python rb ruby rs rust " +
            "swift ts typescript tsx yaml yml"
        ).split(' ').toSet()

    private val CHAT_DARK = chatPalette(0xff7b72, 0xa5d6ff, 0x79c0ff, 0x8b949e, 0xd2a8ff, 0xffa657, 0x7ee787)
    private val CHAT_LIGHT = chatPalette(0xcf222e, 0x0a3069, 0x0550ae, 0x6e7781, 0x8250df, 0x953800, 0x116329)

    private fun chatPalette(keyword: Int, string: Int, value: Int, comment: Int, function: Int, type: Int, tag: Int) = palette(
        Token.KEYWORD to keyword,
        Token.STRING to string,
        Token.ESCAPE to string,
        Token.REGEX to string,
        Token.NUMBER to value,
        Token.CONSTANT to value,
        Token.BOOLEAN to value,
        Token.PROPERTY to tag, // T3 has them in the blue of values, next to the blue of strings: keys and values of JSON look the same
        Token.ATTRIBUTE to value,
        Token.COMMENT to comment,
        Token.FUNCTION to function,
        Token.TYPE to type,
        Token.TAG to tag,
    )

    private val DARK = palette(
        Token.KEYWORD to 0xff678d, // keyword, keyword.*, preproc, punctuation.special
        Token.STRING to 0x5ecc71, // string, text.literal
        Token.NUMBER to 0x68cdf2,
        Token.CONSTANT to 0xffd452, // constant, constant.builtin, variant
        Token.COMMENT to 0x737373,
        Token.FUNCTION to 0x9d6afb, // function, function.definition, function.method
        Token.TYPE to 0xd568ea, // type, type.builtin, type.class, constructor, enum
        Token.PROPERTY to 0xffa359,
        Token.TAG to 0xff855e,
        Token.ATTRIBUTE to 0x60d199,
        Token.ADDED to 0x07c480, // diff.plus
        Token.REMOVED to 0xff2e3f, // diff.minus
        Token.HUNK to 0x60d199, // the diff grammar calls `@@` lines attributes
        Token.VARIABLE to 0xffa359,
        Token.PUNCTUATION to 0x636363,
        Token.OPERATOR to 0x08c0ef, // operator, keyword.operator
        Token.SPECIAL to 0xffab16, // namespace, label, variable.special
        Token.ESCAPE to 0x61d5c0, // string.escape, string.special
        Token.REGEX to 0x64d1db,
        Token.BOOLEAN to 0x68cdf2,
        Token.PARAMETER to 0xa3a3a3,
    )

    private val LIGHT = palette(
        Token.KEYWORD to 0xd32a61,
        Token.STRING to 0x199f43,
        Token.NUMBER to 0x1ca1c7,
        Token.CONSTANT to 0xd5a910,
        Token.COMMENT to 0x737373,
        Token.FUNCTION to 0x693acf,
        Token.TYPE to 0xa631be,
        Token.PROPERTY to 0xd47628,
        Token.TAG to 0xd5512f,
        Token.ATTRIBUTE to 0x18a46c,
        Token.ADDED to 0x18a46c,
        Token.REMOVED to 0xd52c36,
        Token.HUNK to 0x18a46c,
        Token.VARIABLE to 0xd47628,
        Token.PUNCTUATION to 0x636363,
        Token.OPERATOR to 0x08c0ef,
        Token.SPECIAL to 0xd5901c,
        Token.ESCAPE to 0x16a994,
        Token.REGEX to 0x17a5af,
        Token.BOOLEAN to 0x1ca1c7,
        Token.PARAMETER to 0x636363,
    )

    private fun palette(vararg inks: Pair<Int, Int>): IntArray = IntArray(Token.COUNT).also { all ->
        for ((kind, rgb) in inks) all[kind] = (0xff shl 24) or rgb
    }
}
