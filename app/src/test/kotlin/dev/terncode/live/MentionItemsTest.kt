// The project and machine cases are ported from T3 Code packages/client-runtime/src/composerThreadItems.test.ts at 2fe9f932
// (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.feature.composer.search.Suggestion
import dev.terncode.feature.projects.Project
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class MentionItemsTest {
    private val here = "env-composer"

    private fun project(id: String, environmentId: String = here, archived: Boolean = false) =
        Project(environmentId, id, "Common library", "/work/Shared code", "", false, archived, null, emptyList(), emptyList())

    @Test
    fun `references projects by their host folder, leaving out other machines and archives`() {
        val projects = listOf(project("common"), project("remote", "other"), project("archived", archived = true))
        val expected = listOf(Suggestion.Project("Common library", "/work/Shared code"))
        assertEquals(expected, MentionItems.projects(projects, here, " COMMON "))
        assertEquals(expected, MentionItems.projects(projects, here, "shared"))
        assertEquals(emptyList<Suggestion.Project>(), MentionItems.projects(projects, here, ""))
        assertEquals(emptyList<Suggestion.Project>(), MentionItems.projects(projects, here, "missing"))
        // Its parent folder is every project's.
        assertEquals(emptyList<Suggestion.Project>(), MentionItems.projects(projects, here, "work"))
    }

    @Test
    fun `offers the other machines matching the query, never the composer's own`() {
        val machines = listOf("env-here" to "Laptop", "env-vps" to "Hetzner VPS", "env-mini" to "Mac mini")
        assertEquals(listOf(Suggestion.Machine("env-vps", "Hetzner VPS")), MentionItems.machines(machines, "env-here", "  vps "))
        assertEquals(emptyList<Suggestion.Machine>(), MentionItems.machines(machines, "env-here", "lap"))
        assertEquals(emptyList<Suggestion.Machine>(), MentionItems.machines(machines, "env-here", ""))
    }

    @Test
    fun `a thread's pull requests with a snapshot, none put aside`() {
        val links = Json.parseToJsonElement(
            """[{"host":"github.com","repository":"o/r","number":7,"url":"https://github.com/o/r/pull/7","source":"agent","linkedAt":"2026-01-01",
               "snapshot":{"state":"open","title":"Fix login","headBranch":"f","baseBranch":"main","isDraft":false,"updatedAt":"2026-01-02"}},
               {"host":"github.com","repository":"o/r","number":8,"url":"u","source":"stack-dismissed","linkedAt":"x","snapshot":{"title":"t"}},
               {"host":"github.com","repository":"o/r","number":9,"url":"u","source":"agent","linkedAt":"x","snapshot":null}]""",
        )
        val found = MentionItems.linked(links)
        assertEquals(listOf(7), found.map { it.number })
        assertEquals("Fix login", found[0].title)
        assertEquals("2026-01-02", found[0].updatedAt)
    }
}
