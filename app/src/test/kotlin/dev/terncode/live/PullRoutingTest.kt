package dev.terncode.live

import dev.terncode.calls.Answer
import dev.terncode.calls.text
import dev.terncode.calls.value
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PullRoutingTest {
    private fun json(text: String) = Json.parseToJsonElement(text) as JsonObject

    private inner class Fake(override val environmentId: String, override var trust: PullTrust, val account: String = "7", var says: Answer) : RoutedMachine {
        override var isOnline = true
        override val hasChecks = true
        val heard = ArrayList<String>()
        override suspend fun here(method: String, payload: JsonObject, millis: Long): Answer {
            heard += method.removePrefix("pullRequests.")
            return if (method.startsWith("pullRequests.routing")) Answer.Given(json("""{"accountId":"$account","host":"example.com","provider":"github","viewer":"v","projectTitle":"P","workspaceRoot":"/p"}""")) else says
        }
    }

    @Test
    fun `another machine answers only when trusted and signed in as the same account, and an action is never done twice`() = runBlocking {
        val home = Fake("home", PullTrust.Act, says = Answer.None)
        val other = Fake("other", PullTrust.Off, says = Answer.Given(json("""{"projectId":"theirs","state":"open"}""")))
        val stranger = Fake("stranger", PullTrust.Act, account = "8", says = Answer.Given(json("{}")))
        val routing = PullRouting({ listOf(home, stranger, other) }, CoroutineScope(Dispatchers.Unconfined))
        val ref = json("""{"projectId":"mine","repository":"a/b","number":5}""")

        assertSame(Answer.None, routing.ask(home, "pullRequests.summary", ref, 1000))
        assertTrue(other.heard.isEmpty(), "not trusted, not asked")

        other.trust = PullTrust.Read
        assertEquals("mine", routing.ask(home, "pullRequests.summary", ref, 1000).value.text("projectId"))

        other.trust = PullTrust.Act
        other.heard.clear()
        assertSame(Answer.None, routing.ask(home, "pullRequests.comment", ref, 1000), "it may have been written")
        assertTrue("comment" !in other.heard)

        // Away, and back while it is waited for: what it was sent then is not sent to the other one too.
        home.isOnline = false
        home.heard.clear()
        routing.ask(home, "pullRequests.comment", ref, 1000)
        assertEquals(1, (home.heard + other.heard).count { it == "comment" })
        assertTrue("summary" !in stranger.heard && "comment" !in stranger.heard)
    }
}
