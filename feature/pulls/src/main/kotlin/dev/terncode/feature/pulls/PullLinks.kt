// Ported from T3 Code packages/client-runtime/src/pullRequestReferences.ts (changeRequestReferenceAutolinker: the host's
// grammar, against the change request's repository; see LinkGrammars), packages/client-runtime/src/pullRequestMarkdown.ts
// (githubEmojiAliases) and
// apps/mobile/src/features/pull-requests/pullRequestAutolinks.ts (nativePullRequestMarkdown: only prose is rewritten)
// at 2fe9f932 (MIT, see NOTICE). T3 walks a parsed tree; here the markdown is scanned for what is not prose.
package dev.terncode.feature.pulls

import java.net.URI
import java.util.Locale

/**
 * A host's references in a body or a comment as links, such as GitHub's `#12`, `owner/repo#12`, a SHA and `@user`; and
 * GitHub's `:alias:` emoji as the emoji ([emoji]). Code, links, HTML and addresses are left as written.
 */
internal class PullLinks private constructor(private val grammar: LinkGrammar?, private val emoji: Boolean) {
    fun markdown(body: String): String {
        if (grammar?.candidate?.containsMatchIn(body) != true && !(emoji && ':' in body)) return body
        val out = StringBuilder(body.length + 64)
        var fence: String? = null
        var indented = false
        var pre = false
        var blank = true
        for ((i, line) in body.split('\n').withIndex()) {
            if (i > 0) out.append('\n')
            // A backtick fence has no backtick after it; such a line is a code span.
            val opens = FENCE.find(line)?.groupValues?.takeUnless { it[1][0] == '`' && '`' in it[2] }
            val inFence = fence
            if (line.isNotBlank()) indented = inFence == null && INDENTED.containsMatchIn(line) && (indented || blank)
            val preAt = PRE_OPEN.find(line)?.range?.last
            val code = inFence != null || opens != null || indented || pre || preAt != null || DEFINITION.containsMatchIn(line)
            if (inFence != null) {
                if (opens != null && opens[1][0] == inFence[0] && opens[1].length >= inFence.length && opens[2].isBlank()) fence = null
            } else if (opens != null) fence = opens[1]
            if (preAt != null) pre = !PRE_CLOSE.containsMatchIn(line.substring(preAt))
            else if (pre && PRE_CLOSE.containsMatchIn(line)) pre = false
            out.append(if (code) line else prose(line))
            blank = line.isBlank()
        }
        return out.toString()
    }

    /** One line: what lies outside code spans, links, tags and addresses is rewritten. */
    private fun prose(line: String): String {
        val kept = KEPT.findAll(line).map { it.range }.toList()
        fun free(r: IntRange) = kept.none { r.first <= it.last && it.first <= r.last }
        val edits = ArrayList<Triple<Int, Int, String>>()
        if (grammar != null) for (m in grammar.reference.findAll(line)) if (free(m.range)) grammar.link(m)?.let { edits += Triple(m.range.first, m.range.last + 1, it) }
        var end = 0
        if (emoji) for (m in EMOJI.findAll(line)) {
            val emoji = emoji()[m.groupValues[1]] ?: continue
            if (m.range.first < end) continue
            end = m.range.last + 2
            // Keycaps begin with `*`, which would be read as emphasis.
            if (free(m.range.first..m.range.last + 1)) edits += Triple(m.range.first, end, emoji.replace("*", "\\*"))
        }
        if (edits.isEmpty()) return line
        edits.sortBy { it.first }
        val out = StringBuilder(line.length + edits.size * 48)
        var at = 0
        for ((from, to, value) in edits) {
            if (from < at) continue
            out.append(line, at, from).append(value)
            at = to
        }
        return out.append(line, at, line.length).toString()
    }

    companion object {
        private val EMOJI = Regex(":([a-z\\d_+-]+)(?=:)")
        private val FENCE = Regex("^\\s{0,3}(?:(?:[-+*]|\\d{1,9}[.)]) {1,4})?(`{3,}|~{3,})(.*)$")
        private val INDENTED = Regex("^(?: {4}| {0,3}\\t)")
        private val DEFINITION = Regex("^\\s{0,3}\\[[^\\]]+]:\\s")
        private val PRE_OPEN = Regex("<pre\\b", RegexOption.IGNORE_CASE)
        private val PRE_CLOSE = Regex("</pre\\s*>", RegexOption.IGNORE_CASE)

        /** What is not prose within a line: code spans, links and pictures, tags and autolinks, bare addresses. */
        private val KEPT = Regex(
            "(`+).*?\\1|!?\\[[^\\]]*]\\([^)]*\\)|!?\\[[^\\]]*]\\[[^\\]]*]|<[^<>\\n]+>|(?:https?://|www\\.)[^\\s<]+|[\\w.+-]+@[\\w-]+\\.[\\w.-]+",
        )

        @Volatile
        private var aliases: Map<String, String>? = null

        private fun emoji(): Map<String, String> = aliases ?: synchronized(this) {
            aliases ?: (PullLinks::class.java.getResourceAsStream("github-emoji.txt")?.bufferedReader(Charsets.UTF_8)?.useLines { lines ->
                lines.filter { it.isNotEmpty() && !it.startsWith("#") }.associate { it.substringBefore(' ') to it.substringAfter(' ') }
            } ?: emptyMap()).also { aliases = it }
        }

        /**
         * By the pull request's [provider] and its [url], whose repository the references are of: GitHub's grammar
         * (on GitHub Enterprise too) or GitLab's, and the emoji both write (T3 3180281ef). A server that does not say the provider: github.com by the key.
         */
        fun of(key: PullKey, provider: String? = null, url: String? = null): PullLinks? {
            val repository = url?.let(::repositoryUrl)
            when (provider) {
                "github" -> repository?.let(GitHubLinks::of)?.let { return PullLinks(it, emoji = true) }
                "gitlab" -> return repository?.let(GitLabLinks::of)?.let { PullLinks(it, emoji = true) }
                null, "" -> Unit
                else -> return null
            }
            val host = key.host.lowercase(Locale.ROOT).ifEmpty { "github.com" }
            if (host != "github.com") return null
            return GitHubLinks.of("https://$host/${key.repository}")?.let { PullLinks(it, emoji = true) }
        }

        /** T3 `parseChangeRequestUrl(...).link.repositoryUrl`: the repository of a pull or merge request's address. */
        internal fun repositoryUrl(url: String): String? {
            val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return null
            val scheme = uri.scheme?.lowercase()
            if (scheme != "http" && scheme != "https" || uri.rawAuthority == null) return null
            val path = REPOSITORY.find(uri.rawPath.orEmpty())?.groupValues?.get(1) ?: return null
            return "$scheme://${uri.rawAuthority.lowercase(Locale.ROOT)}$path"
        }

        private val REPOSITORY = Regex("""^(/.+?)/(?:-/merge_requests|pull)/\d+(?:/|$)""")
    }
}
