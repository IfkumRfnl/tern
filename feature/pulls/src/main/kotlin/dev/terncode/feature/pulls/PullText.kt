// What a pull request's text holds besides markdown, after T3 Code packages/client-runtime/src/pullRequestMarkdown.ts
// (splitPullRequestBody: fences, comments and <pre> are left as written; <img>, <video> and HTML tables are read for
// what they show) at 2fe9f932 (MIT, see NOTICE). A picture or a video becomes a
// markdown one, which [ProsePictures] shows in its place; a file uploaded to GitHub does not say which of the two it is.
package dev.terncode.feature.pulls

import dev.terncode.feature.prose.ProsePictures

/** GitHub's HTML in a body or a comment, as the markdown that says the same; code is left as it is. */
object PullText {
    private val FENCE = Regex("^\\s{0,3}(?:(?:[-+*]|\\d{1,9}[.)]) {1,4})?(`{3,}|~{3,})(.*)$")
    private val INDENTED = Regex("^(?: {4}| {0,3}\\t)")
    private val TABLE_START = Regex("^\\s*<table\\b", RegexOption.IGNORE_CASE)
    private val TABLE_END = Regex("</table\\s*>", RegexOption.IGNORE_CASE)
    private val ROW = Regex("<tr\\b[^>]*>(.*?)(?=<tr\\b|</table|</tbody|</thead|$)", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val CELL = Regex("<(t[dh])\\b[^>]*>(.*?)(?=<t[dh]\\b|</tr|$)", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val TAG = Regex("<[A-Za-z/]")
    private val AMPERSAND = Regex("&(?:amp|AMP|#0*38|#[xX]0*26);")
    private val VIDEO_START = Regex("^\\s*<video\\b", RegexOption.IGNORE_CASE)
    private val VIDEO_END = Regex("</video\\s*>", RegexOption.IGNORE_CASE)
    /** Alone on its line, as GitHub writes a file dropped into its field. */
    private val UPLOAD = Regex("^ {0,3}(https://github\\.com/(?:user-attachments/assets/[\\w-]+|[^/\\s]+/[^/\\s]+/assets/\\d+/[\\w-]+))\\s*$")
    private val ATTRIBUTE = Regex("([^\\s\"'=<>/]+)(?:\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'<>`]+)))?")

    private val IMG = Regex("<img\\b((?:[^<>\"']|\"[^\"]*\"|'[^']*')*)/?>", RegexOption.IGNORE_CASE)
    private val VIDEO = Regex("<video\\b((?:[^<>\"']|\"[^\"]*\"|'[^']*')*)>(.*?)</video\\s*>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val SOURCE = Regex("<source\\b((?:[^<>\"']|\"[^\"]*\"|'[^']*')*)/?>", RegexOption.IGNORE_CASE)
    private val LINK = Regex("<a\\b((?:[^<>\"']|\"[^\"]*\"|'[^']*')*)>(.*?)</a\\s*>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val SUMMARY = Regex("<summary\\b[^>]*>(.*?)</summary\\s*>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val HEADING = Regex("<h([1-6])\\b[^>]*>(.*?)</h\\1\\s*>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val BREAK = Regex("<br\\s*/?>", RegexOption.IGNORE_CASE)
    private val RULE = Regex("<hr\\s*/?>", RegexOption.IGNORE_CASE)
    private val STRONG = Regex("</?(?:b|strong)\\s*>", RegexOption.IGNORE_CASE)
    private val EMPHASIS = Regex("</?(?:i|em)\\s*>", RegexOption.IGNORE_CASE)
    private val CODE = Regex("</?(?:code|kbd|samp|tt)\\s*>", RegexOption.IGNORE_CASE)
    private val STRIKE = Regex("</?(?:s|del|strike)\\s*>", RegexOption.IGNORE_CASE)

    /** Tags that only lay out or fold: what they hold is shown, they are not. */
    private val PLAIN = Regex(
        "</?(?:p|div|span|sub|sup|small|big|center|details|summary|h[1-6]|picture|ins|u|mark|font|blockquote|dl|dt|dd|ul|ol|li|tbody|thead|tfoot|section|article|g-emoji|a)\\b[^<>]*>",
        RegexOption.IGNORE_CASE,
    )
    private val BLOCK_END = Regex("</(?:p|div|details|center|blockquote|ul|ol|li|section|article|dl)\\s*>|<(?:details|p|div|center)\\b[^<>]*>", RegexOption.IGNORE_CASE)

    fun markdown(body: String): String {
        if (!TAG.containsMatchIn(body) && "/assets/" !in body) return body
        val lines = body.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val out = ArrayList<String>(lines.size)
        var fence: String? = null
        // In an indented code block: after a blank line, and on while lines stay indented or blank.
        var indented = false
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val opens = FENCE.find(line)?.groupValues?.get(1)
            if (line.isNotBlank()) indented = fence == null && INDENTED.containsMatchIn(line) && (indented || out.lastOrNull().orEmpty().isBlank())
            when {
                fence != null -> {
                    if (opens != null && opens[0] == fence[0] && opens.length >= fence.length && FENCE.find(line)!!.groupValues[2].isBlank()) fence = null
                    out += line
                }
                opens != null && !(opens[0] == '`' && '`' in FENCE.find(line)!!.groupValues[2]) -> {
                    fence = opens
                    out += line
                }
                indented -> out += line
                VIDEO_START.containsMatchIn(line) && !VIDEO_END.containsMatchIn(line) -> {
                    // A video tag over a few lines, as GitHub writes one with its sources.
                    val end = (i + 1 until minOf(lines.size, i + VIDEO_LINES)).firstOrNull { VIDEO_END.containsMatchIn(lines[it]) }
                    if (end == null) out += inline(line) else {
                        out += inline(lines.subList(i, end + 1).joinToString(" "))
                        i = end
                    }
                }
                TABLE_START.containsMatchIn(line) -> {
                    val end = (i until minOf(lines.size, i + TABLE_LINES)).firstOrNull { TABLE_END.containsMatchIn(lines[it]) }
                    val table = end?.let { table(lines.subList(i, it + 1).joinToString("\n")) }
                    if (table == null) out += inline(line) else {
                        out += ""
                        out += table
                        out += ""
                        i = end
                    }
                }
                else -> out += UPLOAD.find(line)?.let { "![Attachment](${it.groupValues[1]}${ProsePictures.UNSURE})" } ?: inline(line)
            }
            i++
        }
        return out.joinToString("\n")
    }

    /** One line outside code, outside its code spans. */
    private fun inline(line: String): String {
        if ('<' !in line) return line
        val parts = line.split('`')
        // An odd count of backticks leaves the last part as written: it may close on a later line.
        return parts.mapIndexed { n, part -> if (n % 2 == 1 || (n == parts.lastIndex && parts.size % 2 == 0)) part else html(part) }.joinToString("`")
    }

    internal fun html(text: String): String {
        var s = text
        // Only a web address becomes a link: `javascript:` and the like stay as they were written.
        s = VIDEO.replace(s) { m -> (attribute(m.groupValues[1], "src") ?: SOURCE.find(m.groupValues[2])?.let { attribute(it.groupValues[1], "src") })?.takeIf(::isWeb)?.let { "![Video](${destination(if (UPLOAD.matches(it)) it + ProsePictures.UNSURE else it)})" } ?: m.value }
        s = IMG.replace(s) { m ->
            val alt = label(attribute(m.groupValues[1], "alt"))
            attribute(m.groupValues[1], "src")?.takeIf(::isWeb)?.let { src -> "![${alt.ifEmpty { "Image" }}](${destination(src)})" } ?: alt
        }
        s = LINK.replace(s) { m ->
            val words = html(m.groupValues[2]).trim()
            attribute(m.groupValues[1], "href")?.takeIf { it.isNotBlank() }?.let { href -> if (words.startsWith("![")) "[$words](${destination(href)})" else "[${words.ifEmpty { href }}](${destination(href)})" } ?: words
        }
        s = SUMMARY.replace(s) { m -> "\n\n**${html(m.groupValues[1]).trim()}**\n\n" }
        s = HEADING.replace(s) { m -> "\n\n" + "#".repeat(m.groupValues[1].toInt()) + " " + html(m.groupValues[2]).trim() + "\n\n" }
        s = BREAK.replace(s, "\n")
        s = RULE.replace(s, "\n\n---\n\n")
        s = STRONG.replace(s, "**")
        s = EMPHASIS.replace(s, "*")
        s = CODE.replace(s, "`")
        s = STRIKE.replace(s, "~~")
        s = BLOCK_END.replace(s, "\n\n")
        s = PLAIN.replace(s, "")
        return s
    }

    /** An HTML table as a markdown one; null for one that a markdown table cannot say (a cell over two). */
    internal fun table(html: String): String? {
        if (Regex("\\b(?:col|row)span\\b", RegexOption.IGNORE_CASE).containsMatchIn(html)) return null
        val rows = ROW.findAll(html).map { r -> CELL.findAll(r.groupValues[1]).map { cell(it.groupValues[2]) }.toList() }.filter { it.isNotEmpty() }.toList()
        if (rows.isEmpty()) return null
        val columns = rows.maxOf { it.size }
        fun line(cells: List<String>) = "| " + (cells + List(columns - cells.size) { "" }).joinToString(" | ") + " |"
        return (listOf(line(rows[0]), "|" + " --- |".repeat(columns)) + rows.drop(1).map(::line)).joinToString("\n")
    }

    private fun cell(raw: String): String = html(raw.replace(Regex("</t[dh]\\s*>", RegexOption.IGNORE_CASE), "")).replace(Regex("\\s*\\n\\s*"), " ").trim().replace("|", "\\|")

    /** A web address, or one of the page it stands on ([PageLinks]). */
    private fun isWeb(url: String): Boolean = url.trim().let { it.startsWith("/") || it.startsWith("../") || it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true) }

    private fun attribute(attributes: String, name: String): String? = ATTRIBUTE.findAll(attributes).firstOrNull { it.groupValues[1].equals(name, ignoreCase = true) }
        ?.let { m -> (m.groups[2] ?: m.groups[3] ?: m.groups[4])?.value }?.replace(AMPERSAND, "&")

    private fun label(s: String?): String = s.orEmpty().replace(Regex("[\\[\\]\\n]"), " ").trim()

    /** A destination with a space or a parenthesis goes in angle brackets. */
    private fun destination(url: String): String = url.trim().let { if (it.any { c -> c == ' ' || c == '(' || c == ')' }) "<$it>" else it }

    private const val TABLE_LINES = 64
    private const val VIDEO_LINES = 8
}
