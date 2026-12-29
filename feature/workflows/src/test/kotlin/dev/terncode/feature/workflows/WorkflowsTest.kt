package dev.terncode.feature.workflows

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WorkflowsTest {
    private fun run(id: String, status: String, at: String, parent: String = "null") =
        """{"runId":"$id","workflow":"fix","version":1,"title":"Fix $id","status":"$status","detail":null,"result":null,"pauses":0,"retired":false,"resumesAt":null,"parentRunId":$parent,"parentStep":null,"startedAt":"$at","updatedAt":"$at","endedAt":null}"""

    private fun ask(id: String, name: String) =
        """{"runId":"$id","name":"$name","request":{"title":"Ship?","choices":["yes","no",3],"choiceDetails":[{"value":"no","description":"Stops it","requireReason":true}],"links":[{"label":"PR","url":"https://x"},{"label":"bad","url":"javascript:1"}],"data":{"body":"**why**"}},"askedAt":"2026-12-01T00:00:0${name.length}Z","thread":null}"""

    @Test
    fun `a list and what changes in it`() {
        val one = RunLists("e").after(Json.parseToJsonElement("""{"workflows":[{"name":"fix","version":1,"triggers":["daily"]}],"runs":[${run("a", "running", "2026-12-01T01:00:00Z")},${run("b", "paused", "2026-12-01T02:00:00Z")}],"questions":[${ask("a", "q")}],"definition":{"revision":1,"problem":"Line 3"}}"""))
        assertEquals(listOf("b", "a"), one.runs.map { it.id })
        assertEquals("Line 3", one.problem)
        val a = one.asks.single()
        assertEquals(listOf("yes", "no"), a.choices.map { it.value })
        assertTrue(a.choices[1].needsReason)
        assertEquals(listOf("PR" to "https://x"), a.links)
        assertEquals("**why**", a.body)
        val two = one.after(Json.parseToJsonElement("""{"_tag":"changed","runs":[${run("a", "waiting", "2026-12-01T01:00:00Z")},${run("c", "running", "2026-12-01T03:00:00Z", "\"a\"")}],"removed":["b"],"questions":[${ask("c", "qq")}],"closed":[{"runId":"a","name":"q"}]}"""))
        assertEquals(listOf("c" to "running", "a" to "waiting"), two.runs.map { it.id to it.status })
        assertEquals(listOf("e/c/qq"), two.asks.map { it.key })
        assertEquals(listOf("daily"), two.triggers["fix"])
    }

    @Test
    fun `steps and results in words`() {
        val s = Step.of(Json.parseToJsonElement("""{"name":"ask","kind":"ask","status":"completed","attempts":1,"detail":null,"threadId":null,"environmentId":null,"result":{"choice":"yes","answeredBy":"user","reason":"ok"},"said":null,"startedAt":"x","endedAt":"y"}"""))
        assertEquals("You answered yes: ok", s.answer)
        assertEquals(listOf("a: 1", "b: 2"), lines(Json.parseToJsonElement("""{"a":1,"b":["x","y"],"c":null}""")))
    }

    /** T3 #49050 (contracts workflow.ts at 2fe9f932): a capped list says what it leaves out, and runs say where they are. */
    @Test
    fun `a capped list is never all there is`() {
        val progress = ""","progress":{"done":3,"failed":1,"step":{"name":"run-tests","kind":"agent","status":"running","startedAt":"2026-12-01T01:05:00Z"}}"""
        val working = run("a", "running", "2026-12-01T01:00:00Z").dropLast(1) + progress + "}"
        val one = RunLists("e").after(Json.parseToJsonElement("""{"workflows":[],"runs":[$working],"questions":[${ask("b", "qq")},${ask("a", "qq")},${ask("a", "q")}],"unlisted":{"runs":4,"questions":2}}"""))
        assertEquals(Unlisted(4, 2), one.unlisted)
        val a = one.runs.single()
        assertEquals(Progress(3, 1, ProgressStep("run-tests", "agent", "running", "2026-12-01T01:05:00Z")), a.progress)
        assertEquals("run tests", a.phase)
        assertEquals("run tests · 1 failed · fix", rowWords(a))
        assertEquals("Waiting", a.copy(status = "waiting").phase, "only while it works")
        assertEquals(listOf("e/a/q", "e/a/qq", "e/b/qq"), one.asks.map { it.key }, "by time, then run, then name")
        assertEquals("4 more runs and 2 more questions wait on you and are not in this list: it holds only the newest.", unlistedWords(one.unlisted!!))
        assertEquals("1 more run waits on you and is not in this list: it holds only the newest.", unlistedWords(Unlisted(1, 0)))
        val same = one.after(Json.parseToJsonElement("""{"_tag":"changed","runs":[],"removed":[],"questions":[],"closed":[],"unlisted":{"runs":1,"questions":0}}"""))
        assertEquals(Unlisted(1, 0), same.unlisted)
        val all = same.after(Json.parseToJsonElement("""{"_tag":"changed","runs":[],"removed":[],"questions":[],"closed":[]}"""))
        assertNull(all.unlisted, "absent when the list leaves nothing out")
    }

    @Test
    fun `a run the list leaves out brings its own questions`() {
        val d = RunDetail.of("e", Json.parseToJsonElement("""{"run":${run("old", "paused", "2026-11-01T00:00:00Z")},"steps":[],"references":[],"questions":[${ask("old", "ship")}]}"""))
        assertEquals("old", d.run.id)
        assertEquals(listOf("e/old/ship"), d.asks.map { it.key })
        assertEquals(emptyList<Ask>(), RunDetail.of("e", Json.parseToJsonElement("""{"run":${run("x", "paused", "2026-11-01T00:00:00Z")},"steps":[],"references":[]}""")).asks, "older servers")
    }
}
