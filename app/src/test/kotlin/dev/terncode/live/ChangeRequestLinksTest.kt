// Cases from T3 Code at 2fe9f932 (MIT, see NOTICE): apps/mobile/src/features/pull-requests/pullRequestNavigation.test.ts
// ("native PR entry points") and packages/client-runtime/src/changeRequestLinks.test.ts (findProjectOnChangeRequestHost,
// resolveChangeRequestLinkTarget). The last cases are ours.
package dev.terncode.live

import dev.terncode.feature.pulls.PullKey
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class ChangeRequestLinksTest {
    private fun project(id: String, environmentId: String, canonicalKey: String, provider: String, remoteUrl: String = "https://$canonicalKey", webUrl: String? = null) =
        LinkProject(environmentId, id, RepositoryIdentity(canonicalKey, provider, canonicalKey.split('/').drop(1).joinToString("/"), null, null, remoteUrl, webUrl))

    private val all = { _: String -> true }

    // pullRequestNavigation.test.ts

    private val projects = listOf(
        project("project", "remote", "github.com/org/repo", "github", "git@github.com:org/repo.git"),
        project("gitlab", "remote", "git.example/group/sub/repo", "gitlab", "git@git.example:group/sub/repo.git"),
        project("forgejo", "remote", "forgejo.test/org/repo", "forgejo", "http://forgejo.test:3000/org/repo.git"),
    )

    private fun destination(url: String, projectId: String? = "project") = ChangeRequestLinks.destination(url, "remote", projectId, projects, all)

    @Test
    fun `keeps a thread link in its own environment and handles renamed host path shapes`() {
        assertEquals(PullKey("remote", "project", "github.com", "org/repo", 12), destination("https://github.com/org/repo/pull/12/files#diff"))
        val gitlab = destination("https://git.example/group/sub/repo/-/merge_requests/9")
        assertEquals("gitlab", gitlab?.projectId)
        assertEquals("group/sub/repo", gitlab?.repository)
        assertEquals("forgejo.test:3000", destination("http://forgejo.test:3000/org/repo/pulls/3")?.host)
    }

    @Test
    fun `leaves issues, unknown sites, and unscoped links to the external opener`() {
        assertNull(destination("https://github.com/org/repo/issues/12"))
        assertNull(destination("https://example.com/org/repo/pull/12"))
        assertNull(destination("https://github.com/org/repo/pull/12", projectId = null))
    }

    // changeRequestLinks.test.ts

    @Test
    fun `prefers the project checked out from the link's own repository`() {
        val frontend = project("frontend", "e", "github.com/acme/frontend", "github")
        val backend = project("backend", "e", "github.com/acme/backend", "github")
        val t = ChangeRequestLinks.resolve("https://github.com/acme/backend/pull/7", listOf(frontend, backend), all, "e", null, null, lendHostProject = true)
        assertSame(backend, t?.project)
    }

    private val mirrored = project("mirrored", "local", "git.cafe/acme/app", "gitcafe")
    private val sibling = project("sibling", "local", "github.com/acme/tools", "github")
    private val elsewhere = project("elsewhere", "remote", "github.com/acme/app", "github")
    private val three = listOf(mirrored, sibling, elsewhere)
    private val url = "https://github.com/acme/app/pull/7"

    @Test
    fun `opens a mirror's link in its own environment under a project on the link's host`() {
        val t = ChangeRequestLinks.resolve(url, three, all, "local", "mirrored", null, lendHostProject = true)
        assertSame(sibling, t?.project)
        assertEquals("github.com", t?.host)
        assertEquals("acme/app", t?.repository)
        assertEquals(7, t?.number)
    }

    @Test
    fun `finds the checked-out repository in any environment that reads change requests`() {
        assertSame(elsewhere, ChangeRequestLinks.resolve(url, three, all, null, null, "local", lendHostProject = false)?.project)
        assertNull(ChangeRequestLinks.resolve(url, three, { it != "remote" }, null, null, null, lendHostProject = false))
    }

    // Ours

    @Test
    fun `a project whose machine names no web address still opens its pull requests here`() {
        // T3 sets webUrl seldom; the canonical key and the display name are what tell the repository.
        val p = project("p", "e", "github.com/Acme/Web", "github", "git@github.com:Acme/Web.git")
        assertEquals(PullKey("e", "p", "github.com", "acme/web", 38), ChangeRequestLinks.destination("https://github.com/acme/web/pull/38", "e", "p", listOf(p), all))
    }

    @Test
    fun `a link from a thread with no project opens under a machine that has the repository`() {
        val here = project("here", "local", "github.com/acme/tools", "github")
        val key = ChangeRequestLinks.anywhere(url, "local", listOf(here, elsewhere), all)
        assertEquals(PullKey("remote", "elsewhere", "github.com", "acme/app", 7), key)
        // Only the repository itself: a project on the same host is not lent across machines.
        assertNull(ChangeRequestLinks.anywhere("https://github.com/acme/other/pull/7", "local", listOf(here, elsewhere), all))
    }

    @Test
    fun `a project with no provider, a machine not there, or another port is no match`() {
        val bare = LinkProject("e", "p", RepositoryIdentity("github.com/org/repo", null, "org/repo", null, null, "", null))
        assertNull(ChangeRequestLinks.destination("https://github.com/org/repo/pull/1", "e", "p", listOf(bare), all))
        assertNull(ChangeRequestLinks.destination("https://github.com/org/repo/pull/1", "remote", "project", projects) { false })
        assertNull(destination("http://forgejo.test:4000/org/repo/pulls/3"))
    }

    @Test
    fun `repository paths are compared in one spelling`() {
        assertEquals(ChangeRequestLinks.canonicalPath("Org/a (b)"), ChangeRequestLinks.canonicalPath("org/a%20%28b%29"))
        assertEquals(ChangeRequestLinks.canonicalPath("org/a%20(b)"), ChangeRequestLinks.canonicalPath("org/A%20%28B%29"))
        assertEquals("org/%zz", ChangeRequestLinks.canonicalPath("Org/%ZZ"))
    }

    @Test
    fun `reads the pull request paths of each host kind`() {
        assertEquals("group/sub/repo", ChangeRequestLinks.parse("https://gitlab.com/group/sub/repo/-/merge_requests/4")?.repository)
        assertEquals("ws/repo", ChangeRequestLinks.parse("https://bitbucket.org/ws/repo/pull-requests/2")?.repository)
        assertNull(ChangeRequestLinks.parse("https://example.com/ws/repo/pull-requests/2"))
        assertEquals("org/project/_git/web", ChangeRequestLinks.parse("https://dev.azure.com/org/project/_git/web/pullrequest/5")?.repository)
        assertNull(ChangeRequestLinks.parse("https://github.com/org/repo/pull/0"))
        assertNull(ChangeRequestLinks.parse("ftp://github.com/org/repo/pull/3"))
        assertNull(ChangeRequestLinks.parse("https://github.com/org/repo/pull/3x"))
    }

    // packages/shared/src/pullRequestAnchor.test.ts at 2fe9f932: "keeps the commit scope of a PR diff permalink".
    @Test
    fun `keeps the commit scope of a PR diff permalink`() {
        val sha = "a".repeat(40)
        val url = "https://github.com/owner/repo/pull/7"
        val gitlab = "https://gitlab.com/group/repo/-/merge_requests/7"
        assertEquals(sha, ChangeRequestLinks.linkCommit("$url/commits/$sha#diff-abcR5"))
        assertEquals(sha, ChangeRequestLinks.linkCommit("$url/commits/${sha.uppercase()}#diff-abcR5"))
        assertEquals(sha, ChangeRequestLinks.linkCommit("https://codeberg.org/owner/repo/pulls/7/commits/$sha#diff-abcR5"))
        assertNull(ChangeRequestLinks.linkCommit("$url/files#diff-abcR5"))
        assertEquals(sha, ChangeRequestLinks.linkCommit("$gitlab/diffs?commit_id=$sha#${"b".repeat(40)}"))
        assertEquals(sha, ChangeRequestLinks.linkCommit("$gitlab/diffs?commit_id=${sha.uppercase()}#${"b".repeat(40)}"))
        assertNull(ChangeRequestLinks.linkCommit("$gitlab/diffs?commit_id=main"))
        assertNull(ChangeRequestLinks.linkCommit("$gitlab?commit_id=$sha"))
    }
}
