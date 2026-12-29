package dev.terncode.feature.composer.model

/** The draft with every mention as the agent reads it. A mention that was edited away is left as it stands. */
fun wireText(draft: Draft): String {
    val spots = ArrayList<Pair<IntRange, String>>()
    for (m in draft.mentions) {
        val at = findWord(draft.text, m.shown) { r -> spots.none { r.first <= it.first.last && it.first.first <= r.last } }
        if (at >= 0) spots += (at until at + m.shown.length) to m.wire
    }
    val out = StringBuilder(draft.text)
    for ((range, wire) in spots.sortedByDescending { it.first.first }) out.replace(range.first, range.last + 1, wire)
    return trimMessageText(out.toString())
}

/** Only the mentions that are still in [text]. */
fun kept(text: String, mentions: List<Mention>): List<Mention> = mentions.filter { findWord(text, it.shown) { true } >= 0 }

/**
 * A name for [path] that no other mention uses: two files of one name must not be mixed up, so the second one shows
 * its folders too.
 */
fun mentionOf(name: String, path: String, wire: String, others: List<Mention>): Mention {
    val short = "@$name"
    val taken = others.any { it.shown == short && it.wire != wire }
    return Mention(if (taken) "@$path" else short, wire)
}

/** The first free place of [word] as a whole word: `@a.kt` is not in `@a.kts`. */
private fun findWord(text: String, word: String, free: (IntRange) -> Boolean): Int {
    var i = text.indexOf(word)
    while (i >= 0) {
        val end = i + word.length
        if (opens(text, i) && closes(text, end) && free(i until end)) return i
        i = text.indexOf(word, i + 1)
    }
    return -1
}

private fun opens(text: String, at: Int) = at == 0 || text[at - 1].isWhitespace() || text[at - 1] in "([{\"'"

private fun closes(text: String, end: Int): Boolean = when {
    end == text.length || text[end].isWhitespace() -> true
    // A dot that is followed by more of a name is part of it.
    text[end] in ".:" -> end + 1 == text.length || !text[end + 1].isLetterOrDigit()
    else -> text[end] in ",;!?)]}\"'"
}
