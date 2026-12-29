// Where a pull request link points inside the pull request, ported from T3 Code packages/shared/src/pullRequestAnchor.ts
// (parsePullRequestAnchor, pullRequestAnchorMatchesUrl, resolvePullRequestReviewAnchor, pullRequestDiffPathMatches) and
// apps/mobile/src/features/pull-requests/PullRequestRouteScreen.tsx (followLink) at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.feature.pulls

import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest

/** A line or lines a link names: [start] to [end], on the old side ([left]) or the new one. [oldLine]: GitLab's old-side counter. */
data class AnchorRange(val start: Int, val left: Boolean, val end: Int, val endLeft: Boolean, val oldLine: Int = 0)

sealed interface PullAnchor {
    data object Code : PullAnchor
    data object Commits : PullAnchor
    data object Checks : PullAnchor

    /** A file of the changes by the digest of its path, and perhaps lines of it. */
    data class Diff(val digest: String, val range: AnchorRange?) : PullAnchor

    /** A comment or review in the conversation. */
    data class Timeline(val anchor: String) : PullAnchor
    data class Summary(val anchor: String) : PullAnchor
}

object PullAnchors {
    private val COMMIT_ID = Regex("^(?:[a-f0-9]{40}|[a-f0-9]{64})$", RegexOption.IGNORE_CASE)
    private val TAB = Regex("/(?:pulls?|pull-requests|-/merge_requests)/\\d+/([a-z]+)(?:/(.*))?$", RegexOption.IGNORE_CASE)
    private val GITLAB_MR = Regex("/-/merge_requests/\\d+(?:/|$)", RegexOption.IGNORE_CASE)
    private val GITLAB_DIFFS = Regex("/-/merge_requests/\\d+/diffs/?$", RegexOption.IGNORE_CASE)
    private val RAPID = Regex("^line_([a-f0-9]{9})_(A?)(\\d+)$", RegexOption.IGNORE_CASE)
    private val LINE_CODE = Regex("^(?:diff-content-)?([a-f0-9]{40})(?:_(\\d+)_(\\d+))?$", RegexOption.IGNORE_CASE)
    private val DIFF = Regex("^diff-([a-f0-9]{9}|[a-f0-9]{32}|[a-f0-9]{40}|[a-f0-9]{64})(?:([LR])(\\d+)(?:-([LR])(\\d+))?)?$", RegexOption.IGNORE_CASE)
    private val COMMENT = Regex(
        "^(?:(?:issuecomment-|pullrequestreview-|discussion_r|r|commitcomment-|event-|comment-)\\d+|discussion-diff-\\d+(?:[LR]\\d+(?:-[LR]\\d+)?)?)$",
        RegexOption.IGNORE_CASE,
    )
    private val NOTE = Regex("^note_\\d+$", RegexOption.IGNORE_CASE)
    private val SHORT_COMMENT = Regex("^(?:r|discussion-diff-)(\\d+)(?:[lr]\\d+(?:-[lr]\\d+)?)?$")
    private val REVIEW = Regex("^pullrequestreview-\\d+$", RegexOption.IGNORE_CASE)

    /** `parsePullRequestAnchor`: null for a link that names nothing inside the pull request. */
    fun parse(url: String?): PullAnchor? {
        val uri = runCatching { URI(url.orEmpty().trim()) }.getOrNull()?.takeIf { it.scheme != null && it.rawPath != null } ?: return null
        val path = uri.rawPath
        val fallback = tabOf(path) ?: azureTab(uri)
        val anchor = hashOf(url)
        val isGitLab = GITLAB_MR.containsMatchIn(path)
        if (isGitLab) gitLab(anchor, if (GITLAB_DIFFS.containsMatchIn(path)) query(uri, "file") else null)?.let { return it }
        if (anchor.isEmpty()) return fallback
        DIFF.find(anchor)?.let { m ->
            val (digest, side, from, endSide, to) = m.destructured
            if (side.isEmpty()) return PullAnchor.Diff(digest.lowercase(), null)
            val start = from.toIntOrNull() ?: 0
            val end = to.ifEmpty { from }.toIntOrNull() ?: 0
            if (start < 1 || end < 1) return fallback
            return PullAnchor.Diff(digest.lowercase(), AnchorRange(start, side.equals("L", true), end, endSide.ifEmpty { side }.equals("L", true)))
        }
        if ((isGitLab && NOTE.matches(anchor)) || COMMENT.matches(anchor)) return PullAnchor.Timeline(normal(anchor))
        return fallback ?: PullAnchor.Summary(anchor)
    }

    /** `pullRequestAnchorMatchesUrl`: the comment at [url] is the one [anchor] names. */
    fun matches(anchor: String, url: String?): Boolean = normal(hashOf(url)) == normal(anchor)

    /** `resolvePullRequestReviewAnchor`: a review without words of its own is found by the first comment it posted. */
    fun review(anchor: String, comments: List<Comment>, talks: List<Talk>): String {
        if (!REVIEW.matches(anchor)) return anchor
        if (comments.any { matches(anchor, it.url) }) return anchor
        val posted = talks.flatMap { it.comments }.filter { it.url.isNotEmpty() && matches(anchor, it.reviewUrl) }.minByOrNull { it.at } ?: return anchor
        return normal(hashOf(posted.url)).ifEmpty { anchor }
    }

    /** `pullRequestDiffPathMatches`: GitHub names a file by the SHA-256 (once MD5) of its path, GitLab by its SHA-1. */
    fun pathMatches(digest: String, path: String): Boolean {
        val bytes = path.toByteArray(Charsets.UTF_8)
        if (digest.length == 40 || digest.length == 9) return hex("SHA-1", bytes).startsWith(digest)
        return digest == hex(if (digest.length == 32) "MD5" else "SHA-256", bytes)
    }

    /**
     * What a route adds to a pull request's for [url], as T3's `followLink` goes: the changes (at a file), or the page at
     * a comment. Empty where the page itself is meant.
     */
    fun route(url: String): Array<String> = when (val a = parse(url)) {
        PullAnchor.Code -> arrayOf("changes")
        is PullAnchor.Diff -> arrayOf("changes", a.digest)
        is PullAnchor.Timeline -> arrayOf("at", a.anchor)
        PullAnchor.Checks -> arrayOf("at", CHECKS)
        else -> emptyArray()
    }

    /** What [route] put for the page: a comment's anchor, or [CHECKS]. */
    const val CHECKS = "checks"

    /** The page or the changes of [model] were opened by a route that [route] made: [part] and [value] are what it added. */
    fun follow(model: PullModel, part: String, value: String) {
        if (value.isEmpty()) return
        if (part == "at") model.anchor = value else if (part == "changes") model.fileAnchor = value
    }

    private fun tabOf(path: String): PullAnchor? {
        val m = TAB.find(path) ?: return null
        val rest = m.groupValues[2]
        return when (m.groupValues[1].lowercase()) {
            "files", "changes", "diffs", "diff" -> PullAnchor.Code
            "commits" -> if (rest.isEmpty()) PullAnchor.Commits else if (COMMIT_ID.matches(rest.removeSuffix("/"))) PullAnchor.Code else null
            "checks", "pipelines" -> if (rest.isEmpty()) PullAnchor.Checks else null
            else -> null
        }
    }

    // Azure DevOps names the tab in `_a`.
    private fun azureTab(uri: URI): PullAnchor? {
        if (!Regex("/pullrequest/\\d+/?$", RegexOption.IGNORE_CASE).containsMatchIn(uri.rawPath)) return null
        return if (query(uri, "_a")?.lowercase() == "files") PullAnchor.Code else null
    }

    private fun gitLab(anchor: String, file: String?): PullAnchor? {
        RAPID.find(anchor)?.let { m ->
            val line = m.groupValues[3].toIntOrNull() ?: 0
            return PullAnchor.Diff(m.groupValues[1].lowercase(), gitLabLine(line, left = m.groupValues[2].isEmpty()))
        }
        val code = LINE_CODE.find(anchor)
        val digest = code?.groupValues?.get(1) ?: file?.takeIf { anchor.isEmpty() && Regex("^[a-f0-9]{40}$", RegexOption.IGNORE_CASE).matches(it) } ?: return null
        val old = code?.groupValues?.get(2).orEmpty()
        val range = if (old.isEmpty()) null else {
            val oldLine = old.toIntOrNull() ?: 0
            val newLine = code?.groupValues?.get(3)?.toIntOrNull() ?: 0
            // A deleted file has no new side: its new counter is 0.
            if (newLine == 0) gitLabLine(oldLine, left = true) else gitLabLine(newLine, left = false, oldLine = oldLine)
        }
        return PullAnchor.Diff(digest.lowercase(), range)
    }

    private fun gitLabLine(start: Int, left: Boolean, oldLine: Int = 0): AnchorRange? = if (start < 1) null else AnchorRange(start, left, start, left, maxOf(0, oldLine))

    private fun normal(anchor: String): String = anchor.lowercase().let { a -> SHORT_COMMENT.find(a)?.let { "discussion_r" + it.groupValues[1] } ?: a }

    private fun hashOf(url: String?): String {
        val at = url?.indexOf('#') ?: -1
        if (at < 0) return ""
        return runCatching { URLDecoder.decode(url!!.substring(at + 1).replace("+", "%2B"), "UTF-8") }.getOrDefault("")
    }

    private fun query(uri: URI, name: String): String? = uri.rawQuery?.split('&')?.firstOrNull { it.substringBefore('=') == name }?.substringAfter('=', "")
        ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrNull() }

    private fun hex(algorithm: String, bytes: ByteArray): String = MessageDigest.getInstance(algorithm).digest(bytes).joinToString("") { "%02x".format(it) }
}
