// What T3 Code reads into a message beyond CommonMark, after apps/mobile/src/lib/markdownDetails.ts
// (`splitMarkdownDetails`), markdownGithubAlerts.ts (`GITHUB_ALERT_MARKER`), packages/shared/src/markdownMath.ts
// (`mayContainDollarMath`), packages/shared/src/codexMarkdownDirectives.ts with codexFileCitations.ts
// (`resolveCodexFileCitationLink`) and apps/mobile/src/features/review/reviewCommentSelection.ts
// (`parseReviewCommentMessageSegments`) at 2fe9f932, MIT, see NOTICE. Tern draws what these become with what it has:
// a fold as its summary over a quote of what it holds, which [Details] folds, an alert as a quote whose first line is its marked title, a formula in the code font with the
// symbols Unicode has, a citation as a link, a review comment as its file, its words and its diff.
package dev.terncode.feature.thread.model

/** A message's text as Tern's Markdown draws it. Text inside code stays as it is. */
internal object ProseText {
    /** Before the title of an alert, which is a paragraph of its own; what follows is the name of its [Alert]. */
    const val ALERT_MARK = '\uE002'

    fun prepared(text: String): String {
        if (!mayNeed(text)) return text
        var t = text
        if ("<review_comment" in t) t = reviewComments(t)
        if (DETAILS_OPEN.containsMatchIn(t)) t = details(t)
        return lines(t)
    }

    private fun mayNeed(t: String) = '$' in t || "\\(" in t || "[!" in t || ":codex-" in t || "<review_comment" in t || DETAILS_OPEN.containsMatchIn(t)

    /** A review comment someone sent: its file and lines, its words, its diff. Code fences in the diff stay closed. */
    private fun reviewComments(text: String): String = REVIEW.replace(text) { m ->
        val attributes = ATTRIBUTE.findAll(m.groupValues[1]).associate { it.groupValues[1] to unescape(it.groupValues[2]) }
        val file = attributes["filePath"]?.takeIf { it.isNotEmpty() }
        if (file == null || attributes["sectionId"].isNullOrEmpty()) return@replace m.value
        val body = m.groupValues[2]
        val fence = REVIEW_FENCE.findAll(body).lastOrNull()
        val words = body.substring(0, fence?.range?.first ?: body.length).trim()
        val language = fence?.groupValues?.get(2)?.trim()?.ifEmpty { null } ?: "diff"
        val diff = fence?.groupValues?.get(3).orEmpty()
        val ticks = "`".repeat(maxOf(3, (Regex("`+").findAll(diff).maxOfOrNull { it.value.length } ?: 0) + 1))
        val range = attributes["rangeLabel"]?.trim()?.ifEmpty { null } ?: "line"
        val head = "**${escape(file)}** · ${escape(range)}"
        listOf(head, words, "$ticks$language\n$diff\n$ticks").filter { it.isNotEmpty() }.joinToString("\n\n", "\n\n", "\n\n")
    }

    /** `<details>` at the start of a line, outside code, as a quote under its summary; one not closed yet runs to the end. */
    private fun details(text: String): String {
        val lines = text.split('\n')
        val out = ArrayList<String>(lines.size + 4)
        val code = Fences()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (code.inCode(line) || !DETAILS_LINE.containsMatchIn(line)) {
                out += line
                i++
                continue
            }
            val end = closing(lines, i)
            val whole = lines.subList(i, minOf(end + 1, lines.size)).joinToString("\n")
            out += fold(whole)
            i = end + 1
        }
        return out.joinToString("\n")
    }

    /** The line of the `</details>` that closes the one opened on line [from]. */
    private fun closing(lines: List<String>, from: Int): Int {
        var depth = 0
        for (j in from until lines.size) {
            for (tag in DETAILS_TAG.findAll(lines[j])) {
                depth += if (tag.groupValues[1] == "/") -1 else 1
                if (depth == 0) return j
            }
        }
        return lines.size - 1
    }

    private fun fold(whole: String): List<String> {
        val open = DETAILS_TAG.find(whole)!!
        val close = DETAILS_TAG.findAll(whole).lastOrNull()?.takeIf { it.groupValues[1] == "/" && it !== open }
        var body = whole.substring(whole.indexOf('>', open.range.first).let { if (it < 0) whole.length else it + 1 }, close?.range?.first ?: whole.length)
        val summary = SUMMARY.find(body)
        if (summary != null) body = body.substring(summary.range.last + 1)
        val label = summary?.groupValues?.get(1)?.replace(TAG, "")?.let(::entities)?.trim()?.ifEmpty { null } ?: "Details"
        val after = close?.let { whole.substring(it.range.last + 1) }?.trim().orEmpty()
        // A fold inside it is a fold too.
        val inner = body.trim('\n').let { if (DETAILS_OPEN.containsMatchIn(it)) details(it) else it }
        val quoted = if (inner.isBlank()) emptyList() else listOf("") + inner.split('\n').map { if (it.isBlank()) ">" else "> $it" }
        val mark = if (OPEN_ATTRIBUTE.containsMatchIn(open.value)) Details.OPEN else Details.CLOSED
        return listOf("", "$mark **${escape(label)}**") + quoted + listOf("") + (if (after.isEmpty()) emptyList() else listOf(after))
    }

    /** Alerts, formulas and directives, line by line, past fenced and indented code and code spans. */
    private fun lines(text: String): String {
        val code = Fences()
        var quoted = false
        return text.split('\n').joinToString("\n") { line ->
            val out = when {
                code.inCode(line) -> line
                !quoted -> ALERT.matchEntire(line)?.let { "${it.groupValues[1]}$ALERT_MARK${it.groupValues[2].lowercase().replaceFirstChar(Char::uppercaseChar)}\n${it.groupValues[1].trimEnd()}" } ?: inline(line)
                else -> inline(line)
            }
            quoted = QUOTE.containsMatchIn(line)
            out
        }
    }

    /** One line outside code blocks: its code spans as they are, `$…$` and `\(…\)` in the code font, Codex's directives. */
    private fun inline(line: String): String {
        if ('$' !in line && "\\(" !in line && ":codex-" !in line && "::artifact-template" !in line) return line
        val out = StringBuilder(line.length + 8)
        var i = 0
        while (i < line.length) {
            val c = line[i]
            val taken = when {
                c == '\\' && line.startsWith("\\(", i) -> formula(line, i + 2, "\\)")?.let { (tex, end) -> out.append(Formulas.span(tex)); end }
                c == '\\' -> { out.append(line, i, minOf(i + 2, line.length)); minOf(i + 2, line.length) }
                c == '`' -> span(line, i).let { end -> out.append(line, i, end); end }
                c == '$' && !line.startsWith("$$", i) -> dollar(line, i)?.let { (tex, end) -> out.append(Formulas.span(tex)); end }
                c == ':' && line.startsWith(":codex-", i) && (i == 0 || !line[i - 1].isLetterOrDigit()) -> Directives.at(line, i)?.let { (md, end) -> out.append(md); end }
                c == ':' && line.startsWith("::artifact-template", i) && line.substring(0, i).isBlank() -> Directives.template(line, i)?.let { (md, end) -> out.append(md); end }
                else -> null
            }
            if (taken == null) { out.append(c); i++ } else i = taken
        }
        return out.toString()
    }

    /** A code span from [at]: to the end of its closing run, or past its opening run when it is not closed. */
    private fun span(line: String, at: Int): Int {
        var run = at
        while (run < line.length && line[run] == '`') run++
        val ticks = line.substring(at, run)
        var j = line.indexOf(ticks, run)
        while (j >= 0) {
            val end = j + ticks.length
            if ((end >= line.length || line[end] != '`')) return end
            var k = end
            while (k < line.length && line[k] == '`') k++
            j = line.indexOf(ticks, k)
        }
        return run
    }

    /** `$tex$`: closed on its line, not by a `$` after a space, so prices and `$skill` stay words. */
    private fun dollar(line: String, at: Int): Pair<String, Int>? {
        var j = at + 1
        while (j < line.length) {
            if (line[j] == '\\') { j += 2; continue }
            if (line[j] == '$') {
                if (line[j - 1] == ' ' || j == at + 1) return null
                if (j + 1 < line.length && line[j + 1] == '$') return null
                return line.substring(at + 1, j) to j + 1
            }
            j++
        }
        return null
    }

    private fun formula(line: String, from: Int, close: String): Pair<String, Int>? {
        val end = line.indexOf(close, from)
        return if (end <= from) null else line.substring(from, end) to end + close.length
    }

    private fun escape(s: String) = s.replace(MARKUP, "\\\\$0").replace("\n", " ")

    private fun unescape(s: String) = s.replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")

    private fun entities(s: String) = unescape(s).replace("&#39;", "'").replace("&nbsp;", " ")

    /** Where fenced and indented code is, line after line. */
    private class Fences {
        private var fence: String? = null
        private var blank = true
        private var indented = false

        fun inCode(line: String): Boolean {
            val bare = BARE.replace(line, "")
            val open = fence
            val code = when {
                open != null -> { if (bare.trimEnd().let { it.startsWith(open) && it.all { c -> c == open[0] } }) fence = null; true }
                FENCE.find(bare) != null -> { fence = FENCE.find(bare)!!.groupValues[1]; true }
                (blank || indented) && INDENT.containsMatchIn(line) && line.isNotBlank() -> { indented = true; true }
                else -> { indented = indented && line.isBlank(); false }
            }
            blank = line.isBlank()
            return code
        }
    }

    private val DETAILS_OPEN = Regex("<details\\b", RegexOption.IGNORE_CASE)
    private val DETAILS_LINE = Regex("^ {0,3}<details\\b", RegexOption.IGNORE_CASE)
    private val DETAILS_TAG = Regex("<(/?)details\\b[^>]*>?", RegexOption.IGNORE_CASE)
    private val OPEN_ATTRIBUTE = Regex("^<details\\b[^>]*?\\sopen(?:[\\s=/>]|$)", RegexOption.IGNORE_CASE)
    private val SUMMARY = Regex("^\\s*<summary\\b[^>]*>([\\s\\S]*?)</summary\\s*>", RegexOption.IGNORE_CASE)
    private val TAG = Regex("<[^>]*>")
    private val REVIEW = Regex("<review_comment\\b([^>]*)>\\s*([\\s\\S]*?)</review_comment>")
    private val ATTRIBUTE = Regex("([a-zA-Z][a-zA-Z0-9_-]*)=\"([^\"]*)\"")
    private val REVIEW_FENCE = Regex("(`{3,})([^\\s`]*)[^\\n]*\\n([\\s\\S]*?)\\n\\1")
    private val ALERT = Regex("^( {0,3}>[ \\t]?)\\[!(NOTE|TIP|IMPORTANT|WARNING|CAUTION)]\\s*$", RegexOption.IGNORE_CASE)
    private val QUOTE = Regex("^ {0,3}>")
    private val MARKUP = Regex("[\\\\\\[\\]*_`~<&|$^]")
    private val BARE = Regex("^(?:[ \\t]*>)*[ \\t]*")
    private val FENCE = Regex("^(`{3,}|~{3,})")
    private val INDENT = Regex("^(?: {4}|\\t)")
}
