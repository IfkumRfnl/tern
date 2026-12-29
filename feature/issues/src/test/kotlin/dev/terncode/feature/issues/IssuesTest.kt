package dev.terncode.feature.issues

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class IssuesTest {
    private val json = """{"tracker":"github","host":"github.com","scope":"o/r","key":"7","displayKey":"#7","title":"Broken","url":"https://github.com/o/r/issues/7","author":{"login":"a","name":null,"avatarUrl":null},"state":{"category":"open","name":"open"},"createdAt":"2026-12-01T00:00:00Z","updatedAt":"2026-12-01T01:00:00Z","closedAt":null,"assignees":[{"login":"b","name":"Bee","avatarUrl":null}],"labels":[{"name":"bug","color":"d73a4a"}],"commentCount":1,"projectId":"p","projectTitle":"R","writable":true,"capabilities":{"reactions":true},"viewerPermissions":{"setState":true,"comment":true,"edit":false,"labels":false,"assignees":false},"states":[{"category":"open","name":"open"},{"category":"closed","name":"completed"}],"viewer":"a","body":"**Hi**","comments":[{"id":"c1","author":null,"body":"yes","createdAt":"2026-12-01T02:00:00Z","url":null,"internal":true}],"commentsCursor":"x","events":[{"id":"e1","kind":"state-changed","actor":{"login":"a"},"createdAt":"2026-12-01T02:00:00Z","detail":"In Review"}],"linkedPullRequests":[{"repository":"o/r","number":9,"title":"Fix","url":"u","state":"open","isDraft":true,"closesIssue":true}]}"""

    @Test
    fun `an issue as it is sent`() {
        val i = issueOf("e", Json.parseToJsonElement(json))
        assertEquals(IssueKey(IssueScope("e", "p", "github", "github.com", "o/r"), "7"), i.row.key)
        assertEquals("""{"projectId":"p","tracker":"github","host":"github.com","scope":"o/r","key":"7"}""", i.row.key.payload().toString())
        assertEquals(i.row.key, IssueKey.of(i.row.key.args().toList()))
        assertTrue(i.row.isOpen && i.may("comment") && i.can("reactions"))
        assertFalse(i.may("edit"))
        assertEquals("Somebody" to true, i.comments[0].author to i.comments[0].isInternal)
        assertEquals("a moved it to In Review", i.events[0].words)
        assertEquals("draft" to true, i.pulls[0].state to i.pulls[0].closes)
        assertEquals("Bee", i.row.assignees[0].shown)
        // Somebody who may only read it.
        assertNull(issueOf("e", Json.parseToJsonElement(json.replace("\"writable\":true", "\"writable\":false"))).may)
    }

    @Test
    fun `a kept list adds nothing to a tracker that another machine answered for`() {
        fun row(machine: String, key: String, scope: String) = rowOf(machine, Json.parseToJsonElement("""{"tracker":"github","host":"github.com","scope":"$scope","key":"$key"}"""))
        val held = mapOf(
            "away" to HeldIssues(listOf(row("away", "1", "O/R"), row("away", "2", "o/other")), true, emptySet()),
            "here" to HeldIssues(emptyList(), false, setOf(placeOf("github.com", "o/r"))),
        )
        assertEquals(listOf("2"), held.shown("away").map { it.key.key })
    }

    @Test
    fun `what a list is asked for`() {
        assertEquals("""{"state":"open","sort":"updated","limit":50}""", IssueFilter().payload(" ", null, false).toString())
        assertEquals(
            """{"state":"all","involvement":"assigned","sort":"created","limit":50,"projectId":"p","labels":["bug"],"assignee":"b","query":"x","refresh":true}""",
            IssueFilter("all", "assigned", "created", listOf("bug"), Person("b", ""), "e" to "p").payload("x ", null, true).toString(),
        )
        assertEquals(true, colorOf("d73a4a") != null && colorOf("") == null)
    }
}
