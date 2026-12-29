// How a prompt link's `repo` and `pr` URLs are read on every built-in source control host, ported from T3 Code at 678a906e
// (MIT, see NOTICE): packages/client-runtime/src/promptLinks.ts (repositoryUrlOf, isRepositoryRoot, readRepository,
// promptLinkSourceControl, findPromptLinkProjects) and the hosts' recognizeRemote, change request, commit, issue and page
// routes in packages/source-control-{github,gitlab,bitbucket,azure-devops,forgejo,gitcafe}/src/shared/definition.ts.
package dev.terncode.live

import java.net.URI

/** A repository a link names: [host] in lower case, [path] below it as written (`owner/name`), [url] its https page. */
internal data class LinkRepository(val host: String, val path: String, val url: String) {
    /** T3 `promptLinkRepositoryName`: the host too, unless GitHub. */
    val shown: String get() = if (host == GITHUB) path else "$host/$path"

    companion object {
        const val GITHUB = "github.com"
    }
}

internal object PromptForges {
    /** One host kind: whether it serves [hostname], and its routes. [root]: whether a path is a whole repository. */
    private class Forge(
        val kind: String,
        val serves: (String) -> Boolean,
        val pull: Regex,
        val commit: Regex?,
        val issue: Regex?,
        val page: Regex?,
        val keepsGit: Boolean = false,
        val root: (List<String>) -> Boolean = { it.size == 2 },
    )

    private fun labels(host: String) = host.split('.')

    private val FORGES = listOf(
        Forge(
            "gitcafe", { it == "git.cafe" || it == "staging.git.cafe" },
            Regex("^/([^/]+/[^/]+)/pulls?/(\\d+)(?:/|$)"), Regex("^/([^/]+/[^/]+)/commit/([0-9a-f]+)/?$", RegexOption.IGNORE_CASE),
            null, Regex("^/([^/]+/[^/]+)/(?:tree|blob)/[^/]"),
        ),
        Forge(
            "github", { it == "github.com" || it.endsWith(".ghe.com") || "github" in labels(it) },
            Regex("^/([^/]+/[^/]+)/pull/(\\d+)(?:/|$)"), Regex("^/([^/]+/[^/]+)/(?:commit|pull/\\d+/commits)/([0-9a-f]+)/?$", RegexOption.IGNORE_CASE),
            Regex("^/([^/]+/[^/]+)/issues/(\\d+)(?:/|$)"), Regex("^/([^/]+/[^/]+)/(?:tree|blob)/[^/]"),
        ),
        Forge(
            "gitlab", { it == "gitlab.com" || it == "altssh.gitlab.com" || "gitlab" in labels(it) },
            Regex("^/([^/]+(?:/[^/]+)+)/-/merge_requests/(\\d+)(?:/|$)"), Regex("^/([^/]+(?:/[^/]+)+)/-/commit/([0-9a-f]+)/?$", RegexOption.IGNORE_CASE),
            Regex("^/(?!groups/)([^/]+(?:/[^/]+)+)/-/(?:issues(?:/incident)?|work_items)/(\\d+)(?:/|$)"), Regex("^/([^/]+(?:/[^/]+)+?)/-/"),
            root = { it.size >= 2 && "-" !in it },
        ),
        Forge(
            "bitbucket", { it == "bitbucket.org" || it.endsWith(".bitbucket.org") || "bitbucket" in labels(it) },
            Regex("^/([^/]+/[^/]+)/pull-requests/(\\d+)(?:/|$)"), Regex("^/([^/]+/[^/]+)/commits/([0-9a-f]+)/?$", RegexOption.IGNORE_CASE),
            null, Regex("^/([^/]+/[^/]+)/src/[^/]"),
        ),
        Forge(
            "azure-devops", { it == "dev.azure.com" || it.endsWith(".dev.azure.com") || it.endsWith(".visualstudio.com") },
            Regex("^/((?:[^/]+/)*_git/[^/]+)/pullrequest/(\\d+)(?:/|$)"), Regex("^/((?:[^/]+/)*_git/[^/]+)/commit/([0-9a-f]+)/?$", RegexOption.IGNORE_CASE),
            Regex("^/(?:[^/]+/)?[^/]+/_workitems/edit/(\\d+)(?:/|$)"), null, keepsGit = true,
            root = { it.size >= 2 && it[it.size - 2] == "_git" },
        ),
        Forge(
            "forgejo", { it == "codeberg.org" || "forgejo" in labels(it) || "gitea" in labels(it) },
            Regex("^/([^/]+(?:/[^/]+)+)/pulls/(\\d+)(?:/|$)"), Regex("^/([^/]+(?:/[^/]+)+)/commit/([0-9a-f]+)/?$", RegexOption.IGNORE_CASE),
            Regex("^/([^/]+(?:/[^/]+)+)/issues/(\\d+)(?:/|$)"), Regex("^/([^/]+(?:/[^/]+)+?)/src/(?:branch|tag|commit)/[^/]"),
        ),
    )

    private fun uri(value: String): URI? = runCatching { URI(value.trim()) }.getOrNull()?.takeIf { it.scheme?.lowercase() in setOf("http", "https") && it.host != null }

    private fun forgeOf(host: String): Forge? = FORGES.firstOrNull { it.serves(host.lowercase()) }

    /** A change request on a host that serves it: the forge, the repository's URL and the number. */
    private fun changeRequest(value: String): Triple<Forge, String, Int>? {
        val u = uri(value) ?: return null
        val path = u.rawPath ?: return null
        val host = u.host.lowercase()
        for (f in FORGES) {
            // GitHub's route alone names a pull request on any host (GitHub Enterprise Server); readRepository still asks for a known one.
            if (!f.serves(host) && f.kind != "github") continue
            val m = f.pull.find(path) ?: continue
            val number = m.groupValues[2].toIntOrNull()?.takeIf { it > 0 } ?: continue
            return Triple(f, "${origin(u)}/${m.groupValues[1]}", number)
        }
        return null
    }

    private fun origin(u: URI) = "${u.scheme.lowercase()}://${u.rawAuthority.substringAfterLast('@')}"

    /** T3 `repositoryUrlOf`: the repository a change request, commit or page URL is in; else the value itself. */
    private fun repositoryUrlOf(value: String): String {
        changeRequest(value)?.let { return it.second }
        val u = uri(value) ?: return value
        val f = forgeOf(u.host) ?: return value
        val path = u.rawPath ?: return value
        f.commit?.find(path)?.let { return "${origin(u)}/${it.groupValues[1]}" }
        f.page?.find(path)?.let { return "${origin(u)}/${it.groupValues[1]}" }
        return value
    }

    private fun isIssue(value: String): Boolean {
        val u = uri(value) ?: return false
        val f = forgeOf(u.host) ?: return false
        return f.issue?.containsMatchIn(u.rawPath.orEmpty()) == true
    }

    /** T3 `readRepository`: null for an issue, another host, or a path that is not a whole repository. */
    fun repository(value: String): LinkRepository? {
        if (isIssue(value)) return null
        val u = uri(repositoryUrlOf(value)) ?: return null
        val host = u.host.lowercase().let { if (it == "www.github.com") LinkRepository.GITHUB else it }
        val forge = forgeOf(host) ?: return null
        val written = u.rawPath.orEmpty().trimEnd('/').trimStart('/')
        val path = if (forge.keepsGit) written else written.replace(Regex("\\.git$", RegexOption.IGNORE_CASE), "")
        val segments = path.split('/')
        if (segments.size < 2 || segments.any { Regex("^(?:\\.+)?$").matches(it) } || !forge.root(segments)) return null
        val authority = u.rawAuthority.substringAfterLast('@').let { if (it.lowercase() == "www.github.com") LinkRepository.GITHUB else it }
        // A link may say http, but the clone it offers always goes over https.
        return LinkRepository(host, path, "https://$authority/$path")
    }

    /** T3 `promptLinkSourceControl.pullRequest`. */
    fun pullRequest(value: String): Pair<LinkRepository, Int>? {
        val (_, repositoryUrl, number) = changeRequest(value) ?: return null
        val repository = repository(repositoryUrl) ?: return null
        return repository to number
    }

    /** GitCafe mirrors GitHub under the same path, so a checkout cloned from it counts as the GitHub repository. */
    private val MIRRORS = mapOf(LinkRepository.GITHUB to listOf("git.cafe", "staging.git.cafe"))

    /** One spelling of a repository key: lower case, with the SSH hosts of GitLab and Bitbucket on their web hosts. */
    fun key(key: String): String {
        val k = key.lowercase()
        Regex("^altssh\\.gitlab\\.com/(.+)$").find(k)?.let { return "gitlab.com/${it.groupValues[1]}" }
        Regex("^(?:alt)?ssh\\.bitbucket\\.org/([^/]+/[^/]+)$").find(k)?.let { return "bitbucket.org/${it.groupValues[1]}" }
        Regex("^ssh\\.dev\\.azure\\.com/v3/([^/]+)/([^/]+)/([^/]+)$").find(k)?.let { return "dev.azure.com/${it.groupValues[1]}/${it.groupValues[2]}/_git/${it.groupValues[3]}" }
        return k
    }

    /** The keys of projects that hold [repository]. */
    fun keys(repository: LinkRepository): Set<String> =
        (listOf(repository.host) + MIRRORS[repository.host].orEmpty()).mapTo(HashSet()) { key("$it/${repository.path}") }
}
