// The hosts' autolinked references, ported from T3 Code packages/source-control-github/src/shared/referenceAutolinks.ts
// (gitHubReferenceAutolinks) and packages/source-control-gitlab/src/shared/referenceAutolinks.ts (gitLabReferenceAutolinks)
// at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.feature.pulls

import java.net.URI

/** How a host links references in plain text, against one repository (T3 `referenceAutolinks`). */
internal interface LinkGrammar {
    val reference: Regex
    val candidate: Regex

    /** The markdown link for a match of [reference]; null where the host links nothing. */
    fun link(m: MatchResult): String?
}

/** `#12`, `repo#12` and `owner/repo#12`; a SHA of 7 to 40 characters, perhaps `repo@` or `owner/repo@`; `@user` and `@org/team`. */
internal class GitHubLinks private constructor(private val origin: String, private val owner: String, private val repo: String) : LinkGrammar {
    override val reference get() = REFERENCE
    override val candidate get() = CANDIDATE

    override fun link(m: MatchResult): String? {
        val (issueRepo, number, commitRepo, sha, mention) = m.destructured
        fun repository(q: String) = if ('/' in q) q else if (q.isNotEmpty()) "$q/$repo" else "$owner/$repo"
        return when {
            number.isNotEmpty() -> "[${m.value}]($origin/${repository(issueRepo)}/issues/$number)"
            // A run of digits is a number far more often than a SHA.
            sha.isNotEmpty() -> if (!sha.hasHexLetter()) null
            else "[${if (commitRepo.isNotEmpty()) "$commitRepo@" else ""}${sha.take(7)}]($origin/${repository(commitRepo)}/commit/$sha)"
            mention.isNotEmpty() -> {
                val (org, team) = mention.split('/').let { it[0] to it.getOrNull(1) }
                "[${m.value}]($origin/${if (team != null) "orgs/$org/teams/$team" else mention})"
            }
            else -> null
        }
    }

    companion object {
        private val REFERENCE = Regex(
            """(?<![\w./\\-])(?:([\w.-]+/[\w.-]+|[\w-]+)?#([1-9]\d*)|(?:([\w.-]+/[\w.-]+|[\w-]+)@)?([a-f\d]{7,40})(?![\w])|@([a-z\d](?:[a-z\d-]*[a-z\d])?(?:/[a-z\d][a-z\d-]*)?))(?![\w])""",
            RegexOption.IGNORE_CASE,
        )
        private val CANDIDATE = Regex("""[#@]|\b[a-f\d]{7,40}\b""", RegexOption.IGNORE_CASE)

        /** Of the repository at [repositoryUrl], on github.com or a GitHub Enterprise server. */
        fun of(repositoryUrl: String): GitHubLinks? {
            val (origin, path) = split(repositoryUrl) ?: return null
            if (path.size < 2) return null
            return GitHubLinks(origin, path[0], path[1])
        }
    }
}

/**
 * `#12` issues and `!12` merge requests, by `project` (of the same namespace) or a whole `group/sub/project`; `GL-12` and
 * `[issue:12]` (or `[issue:project/12]`); a SHA, qualified the same way with `@`; `@user` and `@group/subgroup`.
 */
internal class GitLabLinks private constructor(private val origin: String, private val path: List<String>) : LinkGrammar {
    override val reference get() = REFERENCE
    override val candidate get() = CANDIDATE

    private fun project(q: String): String = if ('/' in q) q else if (q.isNotEmpty()) path.dropLast(1).joinToString("/") + "/" + q else path.joinToString("/")

    override fun link(m: MatchResult): String? {
        val g = m.groupValues
        val (referenceProject, sigil, number, commitProject, sha) = m.destructured
        val mention = g[6]
        val prefixedIssue = g[7]
        val bracketProject = g[8]
        val bracketIssue = g[9]
        return when {
            number.isNotEmpty() && (sigil == "#" || sigil == "!") ->
                "[${m.value}]($origin/${project(referenceProject)}/-/${if (sigil == "#") "issues" else "merge_requests"}/$number)"
            bracketIssue.isNotEmpty() || (prefixedIssue.isNotEmpty() && m.value.startsWith("GL-")) ->
                "[${m.value.replace("[", "\\[").replace("]", "\\]")}]($origin/${project(bracketProject)}/-/issues/${bracketIssue.ifEmpty { prefixedIssue }})"
            sha.isNotEmpty() -> if (!sha.hasHexLetter()) null
            else "[${if (commitProject.isNotEmpty()) "$commitProject@" else ""}${sha.take(7)}]($origin/${project(commitProject)}/-/commit/$sha)"
            mention.isNotEmpty() && !mention.equals("all", ignoreCase = true) -> "[${m.value}]($origin/$mention)"
            else -> null
        }
    }

    companion object {
        private const val PROJECT = """[\w.-]+(?:/[\w.-]+)*"""
        private val REFERENCE = Regex(
            """(?<![\w./\\-])(?:($PROJECT)?([#!])([1-9]\d*)|(?:($PROJECT)@)?([a-f\d]{7,40})(?![\w/\\@-]|\.{1,3}\w)|@(\w(?:[\w.-]*\w)?(?:/\w(?:[\w.-]*\w)?)*)|GL-([1-9]\d*)|\[issue:(?:($PROJECT)/)?([1-9]\d*)])(?![\w])""",
            RegexOption.IGNORE_CASE,
        )
        private val CANDIDATE = Regex("""[#!@]|\bGL-\d|\[issue:|\b[a-f\d]{7,40}\b""", RegexOption.IGNORE_CASE)

        fun of(repositoryUrl: String): GitLabLinks? {
            val (origin, path) = split(repositoryUrl) ?: return null
            return if (path.size < 2) null else GitLabLinks(origin, path)
        }
    }
}

private fun String.hasHexLetter() = any { it.lowercaseChar() in 'a'..'f' }

/** The origin and the parts of the path of an http(s) address. */
private fun split(url: String): Pair<String, List<String>>? {
    val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase()
    if (scheme != "http" && scheme != "https" || uri.rawAuthority == null) return null
    return "$scheme://${uri.rawAuthority}" to uri.rawPath.orEmpty().split('/').filter { it.isNotEmpty() }
}
