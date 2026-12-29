// Ported from T3 Code packages/shared/src/composerTrigger.ts at bd8b92385 (MIT, see NOTICE). Pull-request mentions (#) come
// with that feature; the trigger already knows them, so `#12` is never taken for anything else. The file link follows
// T3's writer; a path T3's parser would not recognise always gets the `./` T3 adds, also a bare `Makefile`.
package dev.terncode.feature.composer.search

import java.net.URLEncoder

enum class TriggerKind { Path, PullRequest, Slash, Skill }

/**
 * The word being typed at the cursor, if it asks for suggestions. [start] is where its mark stands. [atStart]: nothing but
 * space stands before it, which sending trims. [expands]: a skill named with `:`, whose instructions take its place.
 */
data class Trigger(val kind: TriggerKind, val query: String, val start: Int, val end: Int, val atStart: Boolean = start == 0, val expands: Boolean = false)

/** T3's SCRIPT_PUNCTUATION: full-width and Arabic-script marks, after which a word begins as after a space. */
private const val MARK = "[[\\u3000-\\u303f\\uff00-\\uffef\\u060c\\u061b\\u061f\\u06d4]&&[\\p{P}\\p{S}]]"
private val PullRequest = Regex("(?:^|\\p{Ps}|$MARK)#([\\p{L}\\p{N}][\\p{L}\\p{M}\\p{N}_-]*)?$")
private val NotPullRequest = Regex("^[@\\p{Sc}]")
private val SkillMark = Regex("(?:^|(?<=$MARK))\\p{Sc}((?:(?!$MARK)\\S)*)$")
private val LocalSkillMark = Regex("(?:^|(?<=$MARK)):(?=[\\p{L}\\p{N}_-]|$)((?:(?!$MARK)\\S)*)$")
private val PathMark = Regex("(?:^|(?<=^\\()|(?<=$MARK))@((?:(?!$MARK@)\\S)*)$")
private const val NUMBER = "[0-9][0-9,._]*"
private const val SUM = "$NUMBER(?:[kK]|[mMbBtT]n?|[eE][0-9]+)?"

/** `$5`, `$5-10`, `$1,000+`, `$20/month`, `$3/1M`, `$3/$15` are money, and so is what is typed on the way there. */
private val Amount = Regex("^\\.?$SUM(?:[-–]\\p{Sc}?(?:$SUM)?)?(?:\\+[A-Za-z]*|%)?(?:/\\p{Sc}?(?:$NUMBER)?[A-Za-z]*)*[.,;:!?\\p{Pe}*~\"'«“‘‹’”»›…]*$")

/** `@table.tsx:266-271` names its lines already: there is no file left to look for. */
private val NamesLines = Regex("[^:]:\\d+(?:-\\d+)?[^\\w/\\\\]*$")

/** No name is longer, and the patterns are not for a pasted blob that is one word. */
private const val LONGEST_WORD = 1024

/** JavaScript's `\s`: also the no-break space, which Kotlin's isWhitespace counts too. */
private fun blank(c: Char) = c.isWhitespace() || c == '\u00A0' || c == '\uFEFF'

fun triggerAt(text: CharSequence, cursor: Int): Trigger? {
    val end = cursor.coerceIn(0, text.length)
    var start = end
    while (start > 0 && !blank(text[start - 1])) start--
    if (start == end) return null
    val token = text.subSequence(start, end).toString()
    if (token.length > LONGEST_WORD) return null
    if (token[0] == '/') return if (isPath(text, start, end)) null else Trigger(TriggerKind.Slash, token.drop(1), start, end, atStart = (0 until start).all { blank(text[it]) })
    pullRequest(token, end)?.let { return it }
    LocalSkillMark.find(token)?.let { return Trigger(TriggerKind.Skill, it.groupValues[1], start + it.range.first, end, expands = true) }
    SkillMark.find(token)?.let { return if (Amount.matches(it.groupValues[1])) null else Trigger(TriggerKind.Skill, it.groupValues[1], start + it.range.first, end) }
    return path(token, start, end)
}

private fun path(token: String, start: Int, end: Int): Trigger? {
    val m = PathMark.find(token) ?: return null
    val query = m.groupValues[1]
    if (NamesLines.containsMatchIn(query)) return null
    // The `)` that closes `(@src/a.ts)` ends the mention; `(@app/(home)/a.ts` keeps its own pair.
    if (token.getOrNull(m.range.first - 1) == '(' && query.count { it == ')' } > query.count { it == '(' }) return null
    return Trigger(TriggerKind.Path, query, start + m.range.first, end)
}

/** A second slash or backslash makes the whole word a path, even when the cursor stands before it. */
private fun isPath(text: CharSequence, start: Int, cursor: Int): Boolean {
    var i = start + 1
    while (i < text.length && (i < cursor || !blank(text[i]))) {
        if (text[i] == '/' || text[i] == '\\') return true
        i++
    }
    return false
}

private fun pullRequest(token: String, cursor: Int): Trigger? {
    if (NotPullRequest.containsMatchIn(token)) return null
    val query = (PullRequest.find(token) ?: return null).groupValues[1]
    return Trigger(TriggerKind.PullRequest, query, cursor - query.length - 1, cursor)
}

private val RelativePrefix = Regex("^(~/|\\.{1,2}/)")
private val Rooted = Regex("^(?:[a-zA-Z]:[\\\\/]|[\\\\/])")
private val Scheme = Regex("^[a-zA-Z][a-zA-Z\\d+.-]*:")
private const val NAME = "[\\p{L}\\p{M}\\p{N}._$+@()\\[\\]-]+(?: +[\\p{L}\\p{M}\\p{N}._$+@()\\[\\]-]+)*"
private val RelativePath = Regex("^(?:$NAME/)+(?:$NAME)?$")
private val FileName = Regex("^[\\p{L}\\p{M}\\p{N}._$+()\\[\\]-]+(?: +[\\p{L}\\p{M}\\p{N}._$+()\\[\\]-]+)*\\.[\\p{L}\\p{M}\\p{N}_-]+$")
private val LabelMarks = Regex("[\\\\\\[\\]*_~&`<]")

/** How a file is named for the agent: a markdown link. */
fun fileLink(path: String): String {
    val name = path.substring(maxOf(path.lastIndexOf('/'), path.lastIndexOf('\\')) + 1)
    val label = LabelMarks.replace(name) {
        when (it.value) {
            "[" -> "&#91;"
            "]" -> "&#93;"
            else -> "\\" + it.value
        }
    }
    return "[$label](${if (needsDot(path)) "./" else ""}${encodeUri(path)})"
}

private fun needsDot(path: String): Boolean = path.isNotEmpty() && !Rooted.containsMatchIn(path) &&
    (Scheme.containsMatchIn(path) || !(RelativePrefix.containsMatchIn(path) || RelativePath.matches(path) || FileName.matches(path)))

/** JavaScript's encodeURI, and what T3 encodes on top: ( ) & # ? and the backslash. */
private fun encodeUri(path: String): String = buildString {
    var i = 0
    while (i < path.length) {
        val c = path.codePointAt(i)
        val s = String(Character.toChars(c))
        append(if (c < 128 && c.toChar() in UNTOUCHED) s else URLEncoder.encode(s, "UTF-8").replace("+", "%20"))
        i += s.length
    }
}

private const val UNTOUCHED = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789;/:@=+$,-_.!~*'"
