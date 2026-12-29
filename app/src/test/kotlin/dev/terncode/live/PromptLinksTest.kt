package dev.terncode.live

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PromptLinksTest {
    @Test
    fun `hidden characters are removed from a linked prompt and an unsafe link is refused`() {
        assertEquals(LinkedPrompt("abc", 2), PromptLinks.sanitize("a​b‮c"))
        assertTrue(PromptLinks.parse("?prompt=%E2%80%8B").isFailure)
        assertTrue(PromptLinks.parse("?prompt=x&repo=../etc").isFailure)
    }

    private fun identity(key: String, origin: String? = null) = RepositoryIdentity(key, null, null, null, null, "https://$key", null, origin?.let { RepositoryOrigin(it, null, null) })

    @Test
    fun `a repository link opens the project of that repository, never a fork of it`() {
        val projects = listOf("fork" to identity("github.com/a/t3code", "github.com/me/t3code"), "mine" to identity("github.com/A/T3Code"))
        assertEquals(listOf("mine"), PromptLinks.projects(projects, PromptLinks.repository("a/t3code")!!))
    }

    @Test
    fun `repositories and pull requests of other hosts are read, an issue is refused`() {
        val gitlab = PromptLinks.pullRequest("https://gitlab.example.com/group/sub/app/-/merge_requests/7/diffs")!!
        assertEquals(LinkRepository("gitlab.example.com", "group/sub/app", "https://gitlab.example.com/group/sub/app") to 7, gitlab)
        assertEquals("dev.azure.com/org/proj/_git/app.git", PromptLinks.repository("https://dev.azure.com/org/proj/_git/app.git/pullrequest/3")?.let { "${it.host}/${it.path}" })
        assertEquals("bitbucket.org/ws/app", PromptLinks.repository("http://bitbucket.org/ws/app/src/main/README.md")?.shown)
        assertEquals("a/b", PromptLinks.repository("https://github.example.com/a/b/tree/main")?.path)
        assertEquals(null, PromptLinks.repository("https://github.com/a/b/issues/4"))
        assertEquals(null, PromptLinks.repository("https://example.com/a/b"))
        val projects = listOf("lab" to identity("gitlab.example.com/Group/Sub/App"))
        assertEquals(listOf("lab"), PromptLinks.projects(projects, gitlab.first))
    }
}
