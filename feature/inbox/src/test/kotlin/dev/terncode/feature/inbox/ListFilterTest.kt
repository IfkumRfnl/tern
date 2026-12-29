package dev.terncode.feature.inbox

import dev.terncode.feature.inbox.model.Bucket
import dev.terncode.feature.inbox.model.InboxEnvironment
import dev.terncode.feature.inbox.model.InboxRow
import dev.terncode.feature.inbox.model.InboxState
import dev.terncode.feature.inbox.model.LinkStatus
import dev.terncode.feature.inbox.model.ListFilter
import dev.terncode.feature.inbox.model.ListFilters
import dev.terncode.feature.inbox.model.MachineKind
import dev.terncode.feature.inbox.model.MachineLink
import dev.terncode.feature.inbox.model.RowProject
import dev.terncode.feature.inbox.model.buildSections
import dev.terncode.design.project.ProjectMark
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class ListFilterTest {
    private val shared1 = RowProject("e1", "p1", "harbor", "h", 0, group = "github.com/acme/harbor")
    private val shared2 = RowProject("e2", "p2", "harbor", "h", 0, group = "github.com/acme/harbor")
    private val other = RowProject("e1", "p3", "dock", "d", 0)

    private fun row(id: String, project: RowProject, bucket: Bucket = Bucket.Recent): InboxRow {
        val r = testRow(id, bucket, env = project.environmentId)
        return InboxRow(r.key, project, r.title, r.place, r.time, r.line, r.marks)
    }

    private val state = run {
        val rows = listOf(row("a", shared1), row("b", shared2), row("c", other), row("d", other, Bucket.Working))
        val envs = listOf("e1", "e2").map { InboxEnvironment(it, it, MachineKind.Desktop, 0, MachineLink(LinkStatus.Online)) }
        InboxState(envs, sections = buildSections(rows), projects = listOf(shared1, shared2, other))
    }

    private fun ids(s: InboxState) = s.sections.flatMap { it.rows }.map { it.key.threadId }.sorted()

    @Test
    fun `a project of one repository on two machines is one choice, narrowed by the machine`() {
        val key = ListFilters.projects(state, null).single { it.name == "harbor" }.key
        assertEquals(listOf("a", "b"), ids(ListFilters.apply(state, ListFilter(null, key))))
        assertEquals(listOf("a"), ids(ListFilters.apply(state, ListFilter("e1", key))))
        assertEquals(listOf("a", "c", "d"), ids(ListFilters.apply(state, ListFilter("e1", null))))
        // A machine or project that is not there reads as all.
        assertSame(state, ListFilters.apply(state, ListFilter("gone", "nothing")))
    }

    @Test
    fun `the scratch projects of every machine are one "No project"`() {
        fun scratch(env: String) = RowProject(env, "s-$env", "Scratch", "s", 0, ProjectMark(env, "", null, "s", 0, isScratch = true))
        val s1 = scratch("e1")
        val s2 = scratch("e2")
        val withScratch = InboxState(state.environments, sections = buildSections(listOf(row("a", shared1), row("x", s1), row("y", s2))), projects = listOf(shared1, s1, s2))
        val none = ListFilters.projects(withScratch, null).single { it.name == "No project" }
        assertEquals(listOf("x", "y"), ids(ListFilters.apply(withScratch, ListFilter(null, none.key))))
    }

    @Test
    fun `the repository key is the origin's when there is one`() {
        val forked = Json.parseToJsonElement("""{"canonicalKey":"github.com/me/harbor","origin":{"canonicalKey":"github.com/acme/harbor"}}""")
        assertEquals("github.com/acme/harbor", ListFilters.repositoryKey(forked))
        assertEquals("github.com/me/harbor", ListFilters.repositoryKey(Json.parseToJsonElement("""{"canonicalKey":"github.com/me/harbor"}""")))
    }
}
