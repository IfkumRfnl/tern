package dev.terncode.sync

/** The first [most] characters of [text], and not half of one. */
internal fun cut(text: String, most: Int): String {
    if (text.length <= most) return text
    return text.substring(0, most - if (text[most - 1].isHighSurrogate()) 1 else 0)
}
