// What is read of a reply follows T3 Code packages/shared/src/readAloud.ts at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.voice

import dev.terncode.markdown.CodeChunk
import dev.terncode.markdown.CodeKind
import dev.terncode.markdown.Heading
import dev.terncode.markdown.Markdown
import dev.terncode.markdown.Paragraph
import dev.terncode.markdown.RichText
import dev.terncode.markdown.Style
import dev.terncode.markdown.TableChunk
import dev.terncode.markdown.TableRow
import dev.terncode.markdown.Target
import dev.terncode.markdown.TargetKind
import java.net.URLDecoder

/** A reply as a person would read it out: a line for every paragraph, item and table row; code, pictures and tags are left out. */
object SpokenReply {
    fun of(markdown: String, skipsCode: Boolean): String {
        val out = StringBuilder()
        // The lines Codex puts around a question are not for ears.
        for (b in Markdown.parse(markdown.replace(QUESTION, ""))) when (b) {
            is Paragraph -> say(out, words(b.text))
            is Heading -> say(out, words(b.text))
            is TableChunk -> {
                if (b.part.first) say(out, row(b.head.cells))
                for (r in b.rows) say(out, row(r))
            }
            is CodeChunk -> if (b.fence.kind == CodeKind.MATH || b.fence.kind == CodeKind.CODE && !skipsCode) say(out, b.text)
            else -> Unit
        }
        return out.toString()
    }

    /** Places to cut [text], none longer than [most]: after a line, else a sentence, else a word. */
    fun parts(text: String, most: Int, from: Int = 0): List<IntRange> {
        val out = ArrayList<IntRange>()
        var at = from
        while (at < text.length) {
            val end = if (text.length - at <= most) text.length else {
                val room = text.substring(at, at + most)
                val cut = room.lastIndexOf('\n').takeIf { it > 0 } ?: SENTENCE.findAll(room).lastOrNull()?.range?.last ?: room.lastIndexOf(' ').takeIf { it > 0 }
                if (cut != null) at + cut + 1 else at + most - (if (room.last().isHighSurrogate()) 1 else 0)
            }
            if (text.substring(at, end).isNotBlank()) out += at until end
            at = end
        }
        return out
    }

    /** T3 `readAloudSentenceStart`: a voice that starts at [at] is given the sentence from its start, unless that is too far before. */
    fun sentenceStart(text: String, at: Int): Int {
        val head = text.substring(maxOf(0, at - MOST_LEAD_IN - 1).coerceAtMost(at), at)
        val end = RESTART.findAll(head).lastOrNull()?.range?.last
        return if (end != null) at - head.length + end + 1 else if (at <= MOST_LEAD_IN) 0 else at
    }

    /** T3 `spokenWordAt`: the word that holds [index], or the next one; from its start to after its end. */
    fun wordAt(text: String, index: Int): Pair<Int, Int> {
        var at = index.coerceIn(0, text.length)
        while (at < text.length && text[at].isWhitespace()) at++
        var start = at
        var end = at
        while (start > 0 && !text[start - 1].isWhitespace()) start--
        while (end < text.length && !text[end].isWhitespace()) end++
        for (w in WORD.findAll(text.substring(start, end))) if (start + w.range.last + 1 > at) return start + w.range.first to start + w.range.last + 1
        return start to end
    }

    private fun row(r: TableRow) = (0 until r.size).map { words(r[it]).trim() }.filter { it.isNotEmpty() }.joinToString(", ")

    private fun say(out: StringBuilder, words: String) {
        for (line in words.split('\n')) {
            val clean = line.replace(SPACES, " ").replace(BEFORE_MARK, "$1").trim()
            if (clean.none { it.isLetterOrDigit() }) continue
            if (out.isNotEmpty()) out.append('\n')
            out.append(clean)
            if (!ENDS.containsMatchIn(clean)) out.append('.')
        }
    }

    private fun words(t: RichText): String {
        val out = StringBuilder()
        var run = 0
        while (run < t.runCount) {
            val target = t.target(run)
            val style = t.style(run)
            val start = t.start(run)
            // A link's label may be of several runs.
            while (target != null && run + 1 < t.runCount && t.target(run + 1) == target) run++
            val shown = t.text.substring(start, t.end(run))
            when {
                style and Style.HTML != 0 -> if (BREAK.matches(shown)) out.append('\n')
                style and Style.IMAGE != 0 -> Unit
                target?.kind == TargetKind.LINK -> out.append(link(shown, target))
                style and Style.CODE != 0 -> out.append(file(shown, FILE_IN_CODE) ?: keys(shown))
                else -> out.append(keys(PATH.replace(shown) { file(it.value, FILE_IN_CODE) ?: it.value }))
            }
            run++
        }
        return out.toString()
    }

    private fun link(label: String, target: Target): String {
        val href = target.href
        if (href == label || href == "http://$label" || href == "https://$label") web(href)?.let { return " $it " }
        val isPlace = href.startsWith("http", true) || href.startsWith("mailto:", true) || href.startsWith("#")
        if (!isPlace) {
            val path = href.removePrefix("file://").substringBefore('#')
            if (label.substringBefore('#').trimEnd(':', *DIGITS).substringAfterLast('/').substringAfterLast('\\') == decoded(path).trimEnd(':', *DIGITS).substringAfterLast('/').substringAfterLast('\\')) file(decoded(href), FILE)?.let { return it }
        }
        return keys(label)
    }

    /** `src/a/Main.kt:12-14`: "Main.kt lines 12 to 14". Null for what is no file. */
    private fun file(path: String, what: Regex): String? {
        val m = what.matchEntire(path) ?: return null
        val (name, line, last) = m.destructured
        return if (line.isEmpty()) name else if (last.isEmpty()) "$name line $line" else "$name lines $line to $last"
    }

    /** A bare address: a place on a code host, a short one as it is, else only whose it is. */
    private fun web(href: String): String? {
        val m = WEB.matchEntire(href) ?: return null
        val host = m.groupValues[1].lowercase().removePrefix("www.")
        val path = m.groupValues[2].split('/').filter { it.isNotEmpty() }
        forge(host, path)?.let { return it }
        val one = path.singleOrNull()
        return if (one == null || m.groupValues[3].isNotEmpty() || host.length + 1 + one.length > SHORT) host else "$host/${decoded(one)}"
    }

    private fun forge(host: String, path: List<String>): String? {
        val site = if (host == "github.com") "GitHub" else if (host == "gitlab.com") "GitLab" else return null
        if (path.isEmpty()) return null
        // GitLab nests groups, and puts `-` between a project and its pages.
        val dash = if (site == "GitLab") path.indexOf("-") else -1
        val project = if (dash > 0) path.take(dash) else if (site == "GitLab") path else path.take(2)
        val rest = path.drop(if (dash > 0) dash + 1 else project.size)
        val repo = project.last()
        val id = rest.getOrNull(1)
        return when {
            id == null -> "$repo on $site"
            rest[0] == "pull" -> "$repo pull request $id"
            rest[0] == "merge_requests" -> "$repo merge request $id"
            rest[0] == "issues" -> "$repo issue $id"
            rest[0] == "commit" -> "$repo commit ${id.take(7)}"
            rest[0] == "blob" && rest.size > 2 -> "${decoded(rest.last())} in $repo"
            else -> "$repo on $site"
        }
    }

    private fun decoded(s: String) = runCatching { URLDecoder.decode(s.replace("+", "%2B"), "UTF-8") }.getOrDefault(s)

    private fun keys(text: String) = if (text.none { it in KEYS }) text else KEY_RUN.replace(text) { m -> " " + m.value.map { KEYS[it] ?: it.toString() }.joinToString(" ") + " " }

    private val KEYS = mapOf(
        '⌘' to "Command", '⌥' to "Option", '⇧' to "Shift", '⌃' to "Control", '⎋' to "Escape", '⏎' to "Return", '↵' to "Return", '⌤' to "Enter", '⌫' to "Delete",
        '⌦' to "Forward Delete", '⇥' to "Tab", '⇪' to "Caps Lock", '⇞' to "Page Up", '⇟' to "Page Down", '↑' to "Up", '↓' to "Down", '←' to "Left", '→' to "Right",
    )

    /** An arrow is a key only after a modifier. */
    private val KEY_RUN = Regex("[⌘⌥⇧⌃]+[↑↓←→]?|[⎋⏎↵⌤⌫⌦⇥⇪⇞⇟]")
    private val DIGITS = CharArray(10) { '0' + it }
    private const val LINES = "(?:(?::|#L)(\\d+)(?:-L?(\\d+))?)?(?::\\d+)?"
    private val FILE = Regex("(?:.*[\\\\/])?([^\\\\/:#]+)$LINES")
    private val FILE_IN_CODE = Regex("(?:[^\\s\"'`<>|]*[\\\\/])([^\\s\\\\/:#\"'`<>|]+\\.[A-Za-z][A-Za-z0-9]{0,9})$LINES")

    /** A whole path in prose, from the root. */
    private val PATH = Regex("(?<![\\w/:.\\\\])(?:[A-Za-z]:[\\\\/]|/)(?:[\\w.@+-]+[\\\\/])+[\\w.@+-]+\\.[A-Za-z][A-Za-z0-9]{0,9}(?::\\d+(?:-\\d+)?)?")
    private val WEB = Regex("https?://(?:[^@/?#]*@)?(\\[[0-9a-f.:]+]|[^/?#:\\[\\]]+)(?::\\d*)?(/[^?#]*)?([?#].*)?", RegexOption.IGNORE_CASE)
    private const val SHORT = 32
    private val BREAK = Regex("<br\\s*/?>", RegexOption.IGNORE_CASE)
    private val SPACES = Regex("[\\s\\u00a0]+")
    private val BEFORE_MARK = Regex(" ([,.;:!?])(?=\\s|$)")
    private val ENDS = Regex("[.!?…:;。！？][\"'”’)\\]]*$")
    private val SENTENCE = Regex("[.!?…。！？][\"'”’)\\]]*\\s")
    private const val MOST_LEAD_IN = 400
    private val RESTART = Regex("[.!?۔।॥][\"'”’“)\\]]*\\s+|[。！？؟][\"'”’)\\]]*\\s*|\n")

    /** Split at spaces and after an end that no space may follow, as Chinese, Japanese and Arabic write it. */
    private val WORD = Regex("[^\\s。！？؟]*[。！？؟]+[\"'”’)\\]）」』]*|[^\\s。！？؟]+")
    private val QUESTION = Regex("(?m)^:::(?:question_for_user\\b.*)?\\s*$")
}
