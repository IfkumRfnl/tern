// Which web links are opened here follows T3 Code packages/client-runtime/src (changeRequestLinks.ts, issueLinks.ts)
// (MIT, see NOTICE): only those on a host that a project of the machine is on, so that a lookalike stays a web link.
// Pull requests and issues are matched as T3 does at 2fe9f932, in ChangeRequestLinks and IssueLinks.
package dev.terncode.live

import dev.terncode.calls.at
import dev.terncode.calls.flag
import dev.terncode.feature.issues.IssueKey
import dev.terncode.feature.issues.IssueScope
import dev.terncode.feature.projects.Project
import dev.terncode.feature.pulls.PullKey
import dev.terncode.nav.Destination
import dev.terncode.shell.FeatureKey
import java.net.URI

internal object WebLinks {
    private val ISSUE = Regex("^https?://([^/]+)/(.+?)/(?:-/)?issues/([0-9]+)(?:[/?#].*)?$")

    /** Null for what the browser is for. [projectId]: where the link stands, preferred when several projects fit. */
    fun destination(backend: Backend, environmentId: String, projectId: String, url: String): Destination? {
        pull(backend, environmentId, projectId, url)?.let { key ->
            // A permalink into one commit opens that commit's changes.
            val commit = ChangeRequestLinks.linkCommit(url)
            return if (commit == null) Destination.At(FeatureKey.PullRequests, *key.args(), *dev.terncode.feature.pulls.PullAnchors.route(url)) else Destination.At(FeatureKey.PullRequests, *key.args(), "commit", commit)
        }
        if (ChangeRequestLinks.parse(url) != null) return null
        if (!backend.calls(environmentId).config.value.at("environment", "capabilities").flag("issues")) return null
        val projects = backend.projectList.value.filter { it.environmentId == environmentId && !it.archived }
        val linked = projects.map { LinkProject(it.environmentId, it.id, RepositoryIdentity.of(backend.repositories[it.environmentId + "/" + it.id])) }
        IssueLinks.resolve(url, linked, projectId)?.let { t ->
            return Destination.At(FeatureKey.Issues, *IssueKey(IssueScope(environmentId, t.project.id, t.tracker, t.host, t.scope), t.key).args())
        }
        // A machine that does not say its projects' repositories: by their remotes.
        if (linked.any { it.identity != null }) return null
        val m = ISSUE.find(url) ?: return null
        val (host, scope, number) = m.destructured
        val tracker = trackerOf(host.lowercase()) ?: return null
        val at = project(projects, host.lowercase(), scope, projectId) ?: return null
        return Destination.At(FeatureKey.Issues, *IssueKey(IssueScope(environmentId, at.id, tracker, host.lowercase(), scope), number).args())
    }

    /** A pull request of a project of this machine as T3 finds it, else of one checked out from its repository on any machine. */
    fun pull(backend: Backend, environmentId: String, projectId: String, url: String): PullKey? {
        val projects = backend.projectList.value.filter { !it.archived }.map { LinkProject(it.environmentId, it.id, RepositoryIdentity.of(backend.repositories[it.environmentId + "/" + it.id])) }
        val loaded = { id: String -> backend.machine(id) != null && backend.calls(id).config.value.isNotEmpty() }
        return ChangeRequestLinks.destination(url, environmentId, projectId, projects, loaded) ?: ChangeRequestLinks.anywhere(url, environmentId, projects, loaded)
    }

    /** T3 `useOpenPullRequestReference`: what was typed into the list's search, when it is a pull request's address or a command with one. */
    fun typed(backend: Backend, text: String): Destination? {
        val url = PullReferences.address(text) ?: return null
        val projects = backend.projectList.value.filter { !it.archived }.map { LinkProject(it.environmentId, it.id, RepositoryIdentity.of(backend.repositories[it.environmentId + "/" + it.id])) }
        val loaded = { id: String -> backend.machine(id) != null && backend.calls(id).config.value.isNotEmpty() }
        val t = ChangeRequestLinks.resolve(url, projects, loaded, null, null, null, lendHostProject = true) ?: return null
        val key = PullKey(t.project.environmentId, t.project.id, t.host, t.repository, t.number)
        return Destination.At(FeatureKey.PullRequests, *key.args(), *dev.terncode.feature.pulls.PullAnchors.route(url))
    }

    internal fun project(projects: List<Project>, host: String, repository: String, preferred: String): Project? {
        val onHost = projects.filter { hostOf(it.repository) == host }
        val same = onHost.filter { runCatching { URI(it.repository).path }.getOrNull()?.trim('/').equals(repository, ignoreCase = true) }
        fun List<Project>.first() = firstOrNull { it.id == preferred } ?: firstOrNull()
        return same.first() ?: onHost.first()
    }

    private fun hostOf(url: String): String? = runCatching { URI(url).authority?.substringAfterLast('@')?.lowercase() }.getOrNull()

    private fun trackerOf(host: String): String? = when {
        host == "github.com" || host.startsWith("github.") -> "github"
        host == "gitlab.com" || host.startsWith("gitlab.") -> "gitlab"
        host == "codeberg.org" -> "forgejo"
        host == "gitcafe.com" -> "gitcafe"
        else -> null
    }
}
