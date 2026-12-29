// The cases with linked pull requests and the exact-number case are ported from T3 Code
// packages/shared/src/composerPullRequestMatches.test.ts at 2fe9f932 (MIT, see NOTICE); the word rule follows
// apps/mobile/src/state/queries.ts (useComposerPullRequestSearch).
package dev.terncode.feature.composer

import dev.terncode.feature.composer.search.Suggestion
import dev.terncode.feature.composer.search.TriggerKind
import dev.terncode.feature.composer.search.foldPullSearch
import dev.terncode.feature.composer.search.linkedFirst
import dev.terncode.feature.composer.search.menuTrigger
import dev.terncode.feature.composer.search.pullMatches
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PullMatchesTest {
    private fun pull(number: Int, updatedAt: String, title: String = "Title $number", repository: String = "owner/repo", host: String = "github.com") =
        Suggestion.Pull(number, title, "https://$host/$repository/pull/$number", "feature", "main", "open", false, host, repository, updatedAt)

    private fun link(repository: String, number: Int, title: String = "$repository $number", host: String = "github.com") =
        pull(number, "2026-01-02T00:00:00.000Z", title, repository, host)

    @Test
    fun `ranks the exact number above newer substring matches`() {
        val found = pullMatches(listOf(pull(1234, "2026-01-03"), pull(123, "2026-01-01"), pull(1230, "2026-01-02")), "123", "owner/repo", limit = 10)
        assertEquals(listOf(123, 1234, 1230), found.map { it.number })
    }

    @Test
    fun `offers a linked pull request from another repository above the project's own`() {
        val found = pullMatches(listOf(pull(4, "2026-01-03"), pull(4, "2026-01-04", repository = "owner/other")), "4", "owner/repo", listOf(link("owner/repo-b", 4)), 10)
        assertEquals(listOf("owner/repo-b#4", "owner/repo#4"), found.map { "${it.repository}#${it.number}" })
    }

    @Test
    fun `puts linked pull requests ahead of a text search, before and after it returns`() {
        val linked = listOf(link("owner/repo", 7, "Fix login"), link("owner/repo", 8), link("owner/repo", 8, "Fix CI", "gitlab.com"))
        assertEquals(listOf(7, 8), linkedFirst(emptyList(), linked, "fix", 10).map { it.number })
        val searched = linkedFirst(listOf(pull(9, "2026-01-05"), pull(8, "2026-01-03")), linked, "fix", 10)
        assertEquals(listOf(linked[0], pull(8, "2026-01-03"), linked[2], pull(9, "2026-01-05")), searched)
    }

    @Test
    fun `words must all stand in the title or the branches, newest first, in the project's repository only`() {
        val all = listOf(pull(1, "2026-01-01", "Fix the login page"), pull(2, "2026-01-02", "Login timeout"), pull(3, "2026-01-03", "Other"))
        assertEquals(listOf(2, 1), pullMatches(all, "LOGIN", "owner/repo").map { it.number })
        assertEquals(listOf(1), pullMatches(all, "login fix", "OWNER/repo").map { it.number })
        assertEquals(listOf(2), pullMatches(all + pull(5, "2026-01-02", "Login timeout", "owner/other"), "timeout", "owner/repo").map { it.number })
        assertEquals(emptyList<Int>(), pullMatches(all, "login", null).map { it.number })
    }

    @Test
    fun `a hash word asks for pull requests and folds as T3 folds`() {
        assertEquals(TriggerKind.PullRequest, menuTrigger("see #42", 7)?.kind)
        assertEquals("σοφοσ", foldPullSearch("ΣΟΦΟς"))
        assertEquals("#42", pull(42, "2026-01-01").label)
        assertEquals("open · Title 42", pull(42, "2026-01-01").about)
    }
}
