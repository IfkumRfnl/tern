// Which issue links open here, ported from T3 Code at 2fe9f932 (MIT, see NOTICE): packages/client-runtime/src/issueLinks.ts
// (resolveIssueLinkTarget), issueBindings and parseIssueUrl of packages/source-control-core/src/shared/definition.ts, and the
// issue routes of packages/source-control-{github,gitlab,forgejo}/src/shared/definition.ts. Standalone trackers (Linear) and
// Azure DevOps work items are not read here.
package dev.terncode.live

import java.net.URI

/** An issue as its address names it. [scope]: its repository, lower case. */
internal class IssueLink(val tracker: String, val host: String, val scope: String, val key: String)

/** Where a project's issues live: its own repository, and the fork its `origin` names on the same host. */
internal data class IssueBinding(val tracker: String, val host: String, val scope: String)

internal class IssueTarget(val project: LinkProject, val tracker: String, val host: String, val scope: String, val key: String)

internal object IssueLinks {
    private val GITHUB = Regex("^/([^/]+/[^/]+)/issues/(\\d+)(?:/|$)")

    // Self-managed GitLab runs on any hostname and nests projects in groups; nothing below `/groups/` is a project's.
    private val GITLAB = Regex("^/(?!groups/)([^/]+(?:/[^/]+)+)/-/(?:issues(?:/incident)?|work_items)/(\\d+)(?:/|$)")
    private val FORGEJO = Regex("^/([^/]+(?:/[^/]+)+)/issues/(\\d+)(?:/|$)")
    private val ORDER = listOf("github", "gitlab", "forgejo")

    private fun isGitHub(host: String) = host == "github.com" || host.endsWith(".ghe.com") || "github" in host.split('.')

    private fun isForgejo(host: String) = host == "codeberg.org" || host.split('.').let { "forgejo" in it || "gitea" in it }

    /** The first host kind that reads [url] as one of its issues; [kind] alone, when a project vouches for the host. */
    fun parse(url: String, kind: String? = null): IssueLink? {
        val uri = http(url) ?: return null
        val host = uri.host.lowercase()
        val path = uri.rawPath ?: return null
        val known = kind != null
        for (tracker in if (kind == null) ORDER else listOf(kind)) {
            val route = when (tracker) {
                "github" -> GITHUB.takeIf { known || isGitHub(host) }
                "gitlab" -> GITLAB
                "forgejo" -> FORGEJO.takeIf { known || isForgejo(host) }
                else -> null
            } ?: continue
            val m = route.find(path) ?: continue
            val number = m.groupValues[2].toLongOrNull()?.takeIf { it in 1..MAX_SAFE } ?: continue
            return IssueLink(tracker, host, m.groupValues[1].lowercase(), number.toString())
        }
        return null
    }

    /** `issueBindings`: the project's repository, then its `origin` fork when that is on the same server. Scopes in lower case. */
    fun bindings(identity: RepositoryIdentity?): List<IssueBinding> {
        val tracker = identity?.provider?.takeIf { it != "unknown" } ?: return emptyList()
        val scope = scopeOf(identity.displayName, identity.owner, identity.name) ?: return emptyList()
        val host = hostOf(identity)
        val primary = IssueBinding(tracker, host, scope.lowercase())
        val origin = identity.origin ?: return listOf(primary)
        if (keyHost(origin.canonicalKey) != keyHost(identity.canonicalKey)) return listOf(primary)
        // The origin keeps no web address, so it is read only on the primary's server.
        val originUrl = origin.remoteUrl?.let(::http)
        val primaryUrl = http(identity.remoteUrl) ?: identity.webUrl?.let(::http)
        if (originUrl != null && (if (primaryUrl == null) authorityOf(originUrl) != host else originOf(originUrl) != originOf(primaryUrl))) return listOf(primary)
        val originScope = scopeOf(origin.displayName ?: origin.canonicalKey.split('/').drop(1).joinToString("/"), null, null)
        if (originScope == null || originScope.equals(scope, ignoreCase = true)) return listOf(primary)
        return listOf(primary, IssueBinding(tracker, host, originScope.lowercase()))
    }

    /**
     * The project an issue link is read through: the one bound to its host and repository, else any on the same tracker and
     * host lending its credentials. A lookalike host matches no project and stays a web link. [preferred] wins a tie.
     */
    fun resolve(url: String, projects: List<LinkProject>, preferred: String?): IssueTarget? {
        val authority = http(url)?.let(::authorityOf)
        val link = parse(url) ?: authority?.let { vouched(url, it, projects) } ?: return null
        val onHost = projects.flatMap { p -> bindings(p.identity).filter { it.tracker == link.tracker && (it.host == link.host || it.host == authority) }.map { p to it } }
        val onAuthority = onHost.filter { it.second.host == authority }
        val bound = onAuthority.ifEmpty { onHost }
        fun List<Pair<LinkProject, IssueBinding>>.first() = firstOrNull { it.first.id == preferred } ?: firstOrNull()
        val own = bound.filter { it.second.scope == link.scope }.first()
        val (project, binding) = own ?: bound.first() ?: return null
        return IssueTarget(project, binding.tracker, binding.host, if (own == null) link.scope else binding.scope, link.key)
    }

    /** A host whose name does not say what it is, such as GitHub Enterprise Server, is vouched for by a project on it. */
    private fun vouched(url: String, authority: String, projects: List<LinkProject>): IssueLink? {
        val hostname = http(url)?.host?.lowercase() ?: return null
        for (p in projects) {
            if (bindings(p.identity).none { it.host == hostname || it.host == authority }) continue
            parse(url, p.identity?.provider)?.let { return it }
        }
        return null
    }

    private fun scopeOf(displayName: String?, owner: String?, name: String?): String? =
        displayName?.ifEmpty { null } ?: if (!owner.isNullOrEmpty() && !name.isNullOrEmpty()) "$owner/$name" else null

    /** `changeRequestHost`: Forgejo names its server with the port its web address or an HTTP remote has. */
    private fun hostOf(identity: RepositoryIdentity): String {
        if (identity.provider == "forgejo") (identity.webUrl?.let(::http) ?: http(identity.remoteUrl))?.let { return authorityOf(it) }
        return keyHost(identity.canonicalKey)
    }

    private fun keyHost(key: String): String = key.substringBefore('/').trim().lowercase().ifEmpty { "unknown" }

    private fun http(s: String): URI? = runCatching { URI(s.trim()) }.getOrNull()?.takeIf { it.scheme?.lowercase() in setOf("http", "https") && it.host != null }

    /** As the web's `URL.host`: the port only when it is not the scheme's own. */
    private fun authorityOf(u: URI): String {
        val default = if (u.scheme.equals("https", true)) 443 else 80
        return if (u.port < 0 || u.port == default) u.host.lowercase() else "${u.host.lowercase()}:${u.port}"
    }

    private fun originOf(u: URI): String = "${u.scheme.lowercase()}://${authorityOf(u)}"

    private const val MAX_SAFE = 9_007_199_254_740_991L
}
