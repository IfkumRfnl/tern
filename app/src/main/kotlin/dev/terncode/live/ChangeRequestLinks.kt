// Where a pull request link opens, ported from T3 Code at 2fe9f932 (MIT, see NOTICE):
// packages/client-runtime/src/changeRequestLinks.ts (resolveChangeRequestLinkTarget), apps/mobile/src/lib/pullRequestNavigation.ts
// (nativePullRequestDestination), the providers' parseChangeRequestUrl, isChangeRequestInRepository and
// canReadChangeRequestOnHost in packages/source-control-*/src/shared/definition.ts, and canonicalRepositoryPath in
// packages/shared/src/git.ts.
package dev.terncode.live

import dev.terncode.calls.at
import dev.terncode.calls.text
import dev.terncode.feature.pulls.PullKey
import java.io.ByteArrayOutputStream
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/** A pull request as its address names it. [authority]: host and port, where the host's kind keeps the port. */
internal class ChangeRequestLink(val host: String, val repository: String, val number: Int, val authority: String?)

/** A project's `repositoryIdentity`, the parts that links are matched with. */
internal class RepositoryIdentity(
    val canonicalKey: String, val provider: String?, val displayName: String?, val owner: String?, val name: String?, val remoteUrl: String, val webUrl: String?,
    val origin: RepositoryOrigin? = null,
) {
    companion object {
        fun of(json: String?): RepositoryIdentity? = json?.let { runCatching { of(Json.parseToJsonElement(it)) }.getOrNull() }

        fun of(e: JsonElement?): RepositoryIdentity? {
            val key = e.text("canonicalKey")?.takeIf { it.isNotBlank() } ?: return null
            val origin = e.at("origin").let { o -> o.text("canonicalKey")?.takeIf { it.isNotBlank() }?.let { RepositoryOrigin(it, o.text("displayName"), o.text("remoteUrl")) } }
            return RepositoryIdentity(key, e.text("provider"), e.text("displayName"), e.text("owner"), e.text("name"), e.at("locator").text("remoteUrl").orEmpty(), e.text("webUrl"), origin)
        }
    }
}

/** The repository the `origin` remote names when the project's own is upstream of it, such as a fork. */
internal class RepositoryOrigin(val canonicalKey: String, val displayName: String?, val remoteUrl: String?)

internal class LinkProject(val environmentId: String, val id: String, val identity: RepositoryIdentity?)

internal class LinkTarget(val project: LinkProject, val host: String, val repository: String, val number: Int)

internal object ChangeRequestLinks {
    private class Route(val path: Regex, val claims: (String) -> Boolean = { true }, val authority: (URI) -> String? = { null })

    private val routes = listOf(
        Route(Regex("^/([^/]+/[^/]+)/pull/(\\d+)(?:/|$)")),
        Route(Regex("^/([^/]+(?:/[^/]+)+)/-/merge_requests/(\\d+)(?:/|$)")),
        // Forgejo names its server with the port, whether there is one or not.
        Route(Regex("^/([^/]+(?:/[^/]+)+)/pulls/(\\d+)(?:/|$)"), authority = { it.rawAuthority.substringAfterLast('@').lowercase() }),
        Route(Regex("^/([^/]+/[^/]+)/pull-requests/(\\d+)(?:/|$)"), claims = ::isBitbucket),
        Route(Regex("^/((?:[^/]+/)*_git/[^/]+)/pullrequest/(\\d+)(?:/|$)"), authority = { u -> if (u.port < 0) null else u.rawAuthority.substringAfterLast('@').lowercase() }),
    )

    private fun isBitbucket(host: String) = host == "bitbucket.org" || host.endsWith(".bitbucket.org") || "bitbucket" in host.split('.')

    /** Null for what is no pull request of a host T3 knows. */
    fun parse(url: String): ChangeRequestLink? {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return null
        if (uri.scheme?.lowercase() !in setOf("http", "https")) return null
        val host = uri.host?.lowercase() ?: return null
        val path = uri.rawPath ?: return null
        for (route in routes) {
            if (!route.claims(host)) continue
            val m = route.path.find(path) ?: continue
            val number = m.groupValues[2].toIntOrNull()?.takeIf { it > 0 } ?: continue
            return ChangeRequestLink(host, canonicalPath(m.groupValues[1]), number, route.authority(uri))
        }
        return null
    }

    /** Where every client opens the link in the app, or null for the browser; see `resolveChangeRequestLinkTarget`. */
    fun resolve(url: String, projects: List<LinkProject>, configLoaded: (String) -> Boolean, environmentId: String?, projectId: String?, primary: String?, lendHostProject: Boolean): LinkTarget? {
        val link = parse(url) ?: return null
        // Matching remotes do not make project ids usable outside the link's environment.
        val candidates = (if (environmentId == null) projects.filter { configLoaded(it.environmentId) } else projects.filter { it.environmentId == environmentId })
            .sortedWith(compareByDescending<LinkProject> { it.id == projectId }.thenByDescending { it.environmentId == primary })
        val project = candidates.firstOrNull { inRepository(it.identity, link) }
            ?: if (!lendHostProject) null
            else candidates.firstOrNull { onHost(it.identity, link) }
                // A folder of several repositories has no remote of its own; the server reads its pull requests through its tracked folders.
                ?: candidates.firstOrNull { it.id == projectId && it.identity == null }
        if (project == null || !configLoaded(project.environmentId)) return null
        return LinkTarget(project, link.authority ?: link.host, link.repository, link.number)
    }

    /** The pull request page for a link written in a thread or page of [projectId]; null for the browser. */
    fun destination(url: String, environmentId: String, projectId: String?, projects: List<LinkProject>, configLoaded: (String) -> Boolean): PullKey? {
        if (projectId.isNullOrEmpty()) return null
        val t = resolve(url, projects, configLoaded, environmentId, projectId, null, lendHostProject = true) ?: return null
        return PullKey(environmentId, t.project.id, t.host, t.repository, t.number)
    }

    /** One checked out from the link's own repository on any machine that is there, this one first. */
    fun anywhere(url: String, primary: String?, projects: List<LinkProject>, configLoaded: (String) -> Boolean): PullKey? {
        val t = resolve(url, projects, configLoaded, null, null, primary, lendHostProject = false) ?: return null
        return PullKey(t.project.environmentId, t.project.id, t.host, t.repository, t.number)
    }

    private val COMMIT_ID = Regex("^(?:[a-f0-9]{40}|[a-f0-9]{64})$", RegexOption.IGNORE_CASE)

    /** The commit a pull request permalink is scoped to (T3 packages/shared/src/pullRequestAnchor.ts `pullRequestLinkCommit`). */
    fun linkCommit(url: String): String? {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return null
        val path = uri.rawPath ?: return null
        val commit = if (Regex("/-/merge_requests/\\d+/diffs/?$", RegexOption.IGNORE_CASE).containsMatchIn(path)) {
            uri.rawQuery?.split('&')?.firstOrNull { it.startsWith("commit_id=") }?.substringAfter('=')
        } else {
            Regex("/pulls?/\\d+/commits/([a-f0-9]+)/?$", RegexOption.IGNORE_CASE).find(path)?.groupValues?.get(1)
        }
        return commit?.takeIf { COMMIT_ID.matches(it) }?.lowercase()
    }

    // Whether a project holds the link's pull request: by its own repository, or by being on its host.

    internal fun inRepository(identity: RepositoryIdentity?, link: ChangeRequestLink): Boolean {
        if (identity?.provider == null || !isAuthorityOf(identity, link)) return false
        return when (identity.provider) {
            "azure-devops" -> canonicalPath(identity.canonicalKey) == canonicalPath("${link.host}/${link.repository}")
            "forgejo" -> webOf(identity)?.let { web -> web.authority().equals(link.authority ?: link.host, ignoreCase = true) && canonicalPath(web.rawPath.orEmpty().trim('/')) == canonicalPath(link.repository) }
                ?: inProjectRepository(forgejoHost(identity), identity, link)
            else -> inProjectRepository(projectHost(identity), identity, link)
        }
    }

    internal fun onHost(identity: RepositoryIdentity?, link: ChangeRequestLink): Boolean {
        if (identity?.provider == null) return false
        return when (identity.provider) {
            "azure-devops" -> false
            "forgejo" -> {
                val web = webOf(identity) ?: return onProjectHost(forgejoHost(identity), identity, link)
                // A server mounted below a path serves only repositories under that mount.
                val mount = web.rawPath.orEmpty().trim('/').split('/').dropLast(2).joinToString("/")
                web.authority().equals(link.authority ?: link.host, ignoreCase = true) && (mount.isEmpty() || link.repository.lowercase().startsWith(mount.lowercase() + "/"))
            }
            else -> onProjectHost(projectHost(identity), identity, link)
        }
    }

    private fun inProjectRepository(host: String, identity: RepositoryIdentity, link: ChangeRequestLink): Boolean {
        val repository = identity.displayName ?: if (identity.owner != null && identity.name != null) "${identity.owner}/${identity.name}" else return false
        return canonicalPath(repository) == canonicalPath(link.repository) && onProjectHost(host, identity, link)
    }

    private fun onProjectHost(host: String, identity: RepositoryIdentity, link: ChangeRequestLink): Boolean =
        isAuthorityOf(identity, link) && (host == link.host.lowercase() || host == link.authority)

    /** An HTTP remote names the server's port; a link to another port is another server. SSH remotes name none. */
    private fun isAuthorityOf(identity: RepositoryIdentity, link: ChangeRequestLink): Boolean {
        val authority = link.authority ?: return true
        val remote = httpOf(identity.remoteUrl) ?: return true
        return remote.authority() == authority
    }

    private fun projectHost(identity: RepositoryIdentity): String = identity.canonicalKey.substringBefore('/').trim().lowercase().ifEmpty { "unknown" }

    private fun forgejoHost(identity: RepositoryIdentity): String = (webOf(identity) ?: httpOf(identity.remoteUrl))?.authority() ?: projectHost(identity)

    private fun webOf(identity: RepositoryIdentity): URI? = identity.webUrl?.let(::httpOf)

    private fun httpOf(s: String): URI? = runCatching { URI(s.trim()) }.getOrNull()?.takeIf { it.scheme?.lowercase() in setOf("http", "https") && it.host != null }

    private fun URI.authority(): String = rawAuthority.substringAfterLast('@').lowercase()

    /** One lower-case spelling of a repository path, however it was escaped: `a%20(b)`, `a%20%28b%29` and `a (b)` are one. */
    fun canonicalPath(path: String): String = path.split('/').joinToString("/") { segment -> decoded(segment)?.lowercase()?.let(::encoded)?.lowercase() ?: segment.lowercase() }

    /** As `decodeURIComponent`: null where it would throw. */
    private fun decoded(s: String): String? {
        if ('%' !in s) return s
        val out = ByteArrayOutputStream()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '%') {
                val byte = s.substring(i + 1, minOf(s.length, i + 3)).takeIf { it.length == 2 }?.toIntOrNull(16) ?: return null
                out.write(byte)
                i += 3
            } else {
                out.write(c.toString().toByteArray(Charsets.UTF_8))
                i++
            }
        }
        val strict = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            strict.decode(ByteBuffer.wrap(out.toByteArray())).toString()
        } catch (_: CharacterCodingException) {
            null
        }
    }

    /** As `encodeURIComponent`. */
    private fun encoded(s: String): String = buildString {
        for (b in s.toByteArray(Charsets.UTF_8)) {
            val c = (b.toInt() and 0xFF).toChar()
            if (c.isLetterOrDigit() && c.code < 128 || c in "-_.!~*'()") append(c) else append('%').append("%02X".format(b.toInt() and 0xFF))
        }
    }
}
