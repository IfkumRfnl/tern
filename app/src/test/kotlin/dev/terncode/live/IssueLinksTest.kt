// Cases from T3 Code at 2fe9f932 (MIT, see NOTICE): packages/client-runtime/src/issueLinks.test.ts (resolveIssueLinkTarget,
// the git-host cases), and the issue routes of packages/source-control-{github,gitlab,forgejo}/src/shared/definition.ts.
// The cases from "a fork" on are ours.
package dev.terncode.live

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class IssueLinksTest {
    private fun project(id: String, repository: String, origin: String? = null, host: String = "github.com", provider: String = "github", remote: String = "https://$host/$repository.git") =
        LinkProject(
            "env", id,
            RepositoryIdentity(
                "$host/$repository", provider, repository, repository.substringBefore('/'), repository.substringAfter('/'), remote, null,
                origin?.let { RepositoryOrigin("$host/$it", it, null) },
            ),
        )

    private val projects = listOf(project("p1", "acme/api"), project("p2", "acme/web"))

    private fun resolve(url: String, all: List<LinkProject> = projects, preferred: String? = null) = IssueLinks.resolve(url, all, preferred)

    @Test
    fun `reads an issue through the project bound to its repository`() {
        val t = resolve("https://github.com/acme/web/issues/7")
        assertEquals(listOf("p2", "github", "github.com", "acme/web", "7"), listOf(t?.project?.id, t?.tracker, t?.host, t?.scope, t?.key))
    }

    @Test
    fun `lends a project on the same host to a repository no project is bound to`() {
        val t = resolve("https://github.com/other/repo/issues/9")
        assertEquals(listOf("p1", "other/repo", "9"), listOf(t?.project?.id, t?.scope, t?.key))
    }

    @Test
    fun `leaves a lookalike host and a pull request ordinary links`() {
        assertNull(resolve("https://github.com.evil.example/acme/web/issues/7"))
        assertNull(resolve("https://github.com/acme/web/pull/7"))
    }

    @Test
    fun `reads the issue routes of each host`() {
        val gitlab = IssueLinks.parse("https://git.example/Group/Sub/Repo/-/issues/incident/12")
        assertEquals(listOf("gitlab", "git.example", "group/sub/repo", "12"), listOf(gitlab?.tracker, gitlab?.host, gitlab?.scope, gitlab?.key))
        assertEquals("work_items", IssueLinks.parse("https://gitlab.com/a/b/-/work_items/3")?.let { "work_items" })
        assertNull(IssueLinks.parse("https://gitlab.com/groups/acme/-/work_items/3"))
        assertEquals("forgejo", IssueLinks.parse("https://codeberg.org/acme/web/issues/4")?.tracker)
        assertNull(IssueLinks.parse("https://git.example/acme/web/issues/4"))
        assertEquals("github", IssueLinks.parse("https://git.example/acme/web/issues/4", "github")?.tracker)
        assertNull(IssueLinks.parse("https://github.com/acme/web/issues/0"))
        assertNull(IssueLinks.parse("ftp://github.com/acme/web/issues/1"))
    }

    @Test
    fun `a fork reads the issues of the repository its origin names`() {
        val fork = project("p3", "upstream/tool", origin = "me/tool")
        assertEquals(listOf(IssueBinding("github", "github.com", "upstream/tool"), IssueBinding("github", "github.com", "me/tool")), IssueLinks.bindings(fork.identity))
        val t = resolve("https://github.com/me/tool/issues/5", projects + fork)
        assertEquals(listOf("p3", "me/tool"), listOf(t?.project?.id, t?.scope))
    }

    @Test
    fun `an origin on another host is not the project's`() {
        val other = LinkProject("env", "p4", RepositoryIdentity("github.com/acme/x", "github", "acme/x", null, null, "", null, RepositoryOrigin("gitlab.com/me/x", "me/x", null)))
        assertEquals(1, IssueLinks.bindings(other.identity).size)
    }

    @Test
    fun `a GitHub Enterprise host is vouched for by a project on it`() {
        val enterprise = project("p5", "team/app", host = "code.corp.example")
        val t = resolve("https://code.corp.example/team/app/issues/31", listOf(enterprise))
        assertEquals(listOf("p5", "code.corp.example", "team/app", "31"), listOf(t?.project?.id, t?.host, t?.scope, t?.key))
        assertNull(resolve("https://code.corp.example/team/app/issues/31", projects))
    }

    @Test
    fun `a Forgejo server keeps its port`() {
        val forgejo = project("p6", "org/repo", host = "forge.test", provider = "forgejo", remote = "http://forge.test:3000/org/repo.git")
        val t = resolve("http://forge.test:3000/org/repo/issues/2", listOf(forgejo))
        assertEquals(listOf("p6", "forge.test:3000", "org/repo"), listOf(t?.project?.id, t?.host, t?.scope))
    }

    @Test
    fun `the project the link stands in wins a tie`() {
        assertEquals("p2", resolve("https://github.com/other/repo/issues/9", preferred = "p2")?.project?.id)
    }
}
