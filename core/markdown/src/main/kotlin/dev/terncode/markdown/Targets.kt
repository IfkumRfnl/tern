package dev.terncode.markdown

/**
 * Which links are T3's own. The forms are those of `packages/shared/src/{composerContextReferences,threadLinks,
 * assistantCitations}.ts` at 58a4e59; the ids in them are checked when one is opened, not here.
 */
internal object Targets {
    private const val CONTEXT = "t3-context://v1/"
    private const val THREAD_1 = "t3-thread://v1/"
    private const val THREAD_2 = "t3-thread://v2/"
    private const val HOSTED = "https://app.t3.codes/threads/"
    private const val CITATION = "t3-citation://v1/"

    fun kind(href: String): TargetKind = when {
        href.startsWith("t3-") -> own(href)
        href.startsWith(HOSTED) && pathParts(href, HOSTED.length) == 2 -> TargetKind.THREAD
        else -> TargetKind.LINK
    }

    private fun own(href: String): TargetKind = when {
        href.startsWith(CONTEXT) && isContext(href) -> TargetKind.CONTEXT
        href.startsWith(THREAD_1) && href.length > THREAD_1.length -> TargetKind.THREAD
        href.startsWith(THREAD_2) && pathParts(href, THREAD_2.length) >= 2 -> TargetKind.THREAD
        href.startsWith(CITATION) && href.length > CITATION.length -> TargetKind.CITATION
        else -> TargetKind.LINK
    }

    /** `kind/id`: a lower-case kind of up to 40 characters and an id of up to 128. */
    private fun isContext(href: String): Boolean {
        val slash = href.indexOf('/', CONTEXT.length)
        if (slash < 0 || slash - CONTEXT.length !in 1..40 || href.length - slash - 1 !in 1..128) return false
        if (href[CONTEXT.length] !in 'a'..'z') return false
        for (at in CONTEXT.length until slash) if (href[at] !in 'a'..'z' && href[at] !in '0'..'9' && href[at] != '-') return false
        for (at in slash + 1 until href.length) if (!isIdChar(href[at])) return false
        return true
    }

    private fun isIdChar(char: Char) = char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9' || char == '_' || char == '-'

    /** Parts between slashes that are not empty; 0 when one is empty. */
    private fun pathParts(href: String, from: Int): Int {
        var parts = 0
        var at = from
        while (at <= href.length) {
            val end = href.indexOf('/', at).let { if (it < 0) href.length else it }
            if (end == at) return 0
            parts++
            at = end + 1
        }
        return parts
    }
}

private const val MODEL = "model:"

/**
 * Finds the next skill (`$name`) or model in [text] at or after [from]: its start times 2^32 plus its end, or -1.
 * [before] is the character before the text. The rules are those of the official client's expressions
 * (`apps/mobile/src/lib/enrichedLinkPresentation.ts` at 58a4e59): a skill is not inside a word and not after another
 * currency sign; a model stands after a space, comma, opening bracket or quote, and is followed by one, by the end,
 * or by closing punctuation and then one of those.
 */
internal fun Mentions.next(text: String, from: Int, before: Char): Long {
    for (at in from until text.length) {
        val char = text[at]
        val previous = if (at > 0) text[at - 1] else before
        val length = when {
            skills.isNotEmpty() && isCurrency(char) -> skill(text, at, previous)
            models.isNotEmpty() && char == 'm' && text.startsWith(MODEL, at) -> model(text, at, previous)
            else -> 0
        }
        if (length > 0) return (at.toLong() shl 32) or (at + length).toLong()
    }
    return -1
}

private fun isCurrency(char: Char) = char == '$' || (char > '\u009f' && Character.getType(char) == Character.CURRENCY_SYMBOL.toInt())

private fun isWord(char: Char) = char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9' || char == '_' || char == '-'

private fun Mentions.skill(text: String, at: Int, previous: Char): Int {
    if (isWord(previous) || isCurrency(previous)) return 0
    for (name in skills) {
        val end = at + 1 + name.length
        if (text.startsWith(name, at + 1) && (end >= text.length || !isWord(text[end]))) return end - at
    }
    return 0
}

private fun Mentions.model(text: String, at: Int, previous: Char): Int {
    if (!isSpace(previous) && previous !in ",([\"'“‘‎‏") return 0
    for (source in models) if (text.startsWith(source, at) && endsHere(text, at + source.length)) return source.length
    return 0
}

private fun endsHere(text: String, from: Int): Boolean {
    var at = from
    while (at < text.length && text[at] in ".;:!?)]") at++
    // Curly quotes end one as straight ones do, and so does a possessive (T3 2376f0310e).
    return at >= text.length || isSpace(text[at]) || text[at] in ",\"'”’"
}

private fun isSpace(char: Char) = char.isWhitespace() || char == '﻿'
