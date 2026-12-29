package dev.terncode.feature.pulls

import dev.terncode.calls.Answer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.assertEquals

class PullTroubleTest {
    private fun refused(json: String): Answer {
        val error = Json.parseToJsonElement(json).jsonObject
        return Answer.Refused("PullRequestUnavailableError", "PullRequestUnavailableError", error)
    }

    @Test
    fun `the page says why in words, not the error's name`() {
        val no = refused("""{"_tag":"PullRequestUnavailableError","reason":"repository-without-project","repository":"acme/rocket"}""")
        assertEquals(
            "Couldn't load this pull request. acme/rocket is not a project in T3 Code. Add it as a project to read its change requests.",
            PullTrouble.page(no, "Desk"),
        )
    }

    @Test
    fun `another error keeps the machine's words`() {
        val other = Answer.Refused("Thread not found", "OrchestrationError", JsonObject(emptyMap()))
        assertEquals("Thread not found", said(other, "Desk"))
        assertEquals("Desk did not answer", said(Answer.None, "Desk"))
    }
}
