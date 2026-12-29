package dev.terncode.testing.net

import dev.terncode.testing.outbox.Refusal
import dev.terncode.testing.outbox.Reply
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

/** What the end of a dispatch says about the command. Null: nothing, as if the socket had died (decision 009.5). */
fun interface RepliesUnderTest {
    /** [exit] is the `exit` of T3's `Exit` frame, as JSON. */
    fun of(exit: String): Reply?
}

/** Decision 011.2 on the wire, for a subclass in data/net. */
abstract class RefusalWireSuite(private val replies: RepliesUnderTest) {
    private fun assertKind(expected: Refusal, exit: String, where: String) {
        val reply = replies.of(exit)
        assertEquals(expected, (reply as? Reply.Refused)?.kind, "$where: $reply")
    }

    @TestFactory
    fun `each refusal of T3 is what its source says`(): List<DynamicTest> = T3Refusals.ALL.map { known ->
        DynamicTest.dynamicTest("${known.tag}: ${known.source}") { assertKind(known.kind, T3Refusals.exit(known), known.tag) }
    }

    @TestFactory
    fun `what is wrapped may come after the commit`(): List<DynamicTest> = (T3Refusals.BEFORE_ANYTHING + T3Refusals.PREVIOUSLY_REJECTED).map { known ->
        DynamicTest.dynamicTest(known.tag) {
            val inner = T3Refusals.cause(known.tag, "Command cmd-1 was previously rejected: no")
            val wrapped = T3Refusals.cause("OrchestratorDispatchError", "Failed to dispatch orchestration command message.dispatch (cmd-1).", inner)
            assertKind(Refusal.Ambiguous, T3Refusals.fail(T3Refusals.error(wrapped)), "wrapped in a dispatch error")
            val unknown = T3Refusals.cause("SomethingNew", "x", inner)
            assertKind(Refusal.Ambiguous, T3Refusals.fail(T3Refusals.error(unknown)), "wrapped in something new")
        }
    }

    @Test
    fun `the text decides nothing`() {
        for (text in listOf("Command cmd-1 was previously rejected: no", "OrchestratorCommandPreviouslyRejectedError", "Provider instance fake is disabled for project p.")) {
            assertKind(Refusal.Ambiguous, T3Refusals.fail(T3Refusals.error(null, text)), "no cause: $text")
            assertKind(Refusal.Ambiguous, T3Refusals.fail(T3Refusals.error("\"$text\"", text)), "a cause that is a text: $text")
            assertKind(Refusal.Ambiguous, T3Refusals.fail(T3Refusals.error(T3Refusals.cause("OrchestratorDispatchError", text), text)), "a dispatch error: $text")
        }
    }

    @Test
    fun `a cause in another form is ambiguous`() {
        val names = listOf("""{"name":7}""", """{"name":["OrchestratorProjectionError"]}""", """{"name":"orchestratorprojectionerror"}""")
        for (cause in listOf("null", "7", "[]", "{}", """{"message":"x"}""", """{"_tag":"Fail"}""") + names) {
            assertKind(Refusal.Ambiguous, T3Refusals.fail(T3Refusals.error(cause)), cause)
        }
    }

    @Test
    fun `a recorded refusal`() {
        val recorded = """{"_tag":"Failure","cause":[{"_tag":"Fail","error":{"_tag":"OrchestrationV2DispatchCommandError","commandId":"cmd-1","commandType":"run.interrupt",""" +
            """"message":"No orchestration projection exists for thread thread-does-not-exist.","detail":"No orchestration projection exists for thread thread-does-not-exist.",""" +
            """"cause":{"name":"OrchestratorProjectionError","message":"Failed to load orchestration projection for thread thread-does-not-exist.",""" +
            """"cause":{"name":"ProjectionStoreThreadNotFoundError","message":"No orchestration projection exists for thread thread-does-not-exist."}}}}]}"""
        assertKind(Refusal.BeforeAnything, recorded, "fixtures/frames/exits.jsonl")
        assertEquals("No orchestration projection exists for thread thread-does-not-exist.", (replies.of(recorded) as Reply.Refused).message)
    }

    @Test
    fun `an error of another call is ambiguous, whatever is in it`() {
        val inner = T3Refusals.cause("OrchestratorProjectionError", "x")
        assertKind(Refusal.Ambiguous, T3Refusals.fail("""{"_tag":"SomethingElse","message":"x","cause":$inner}"""), "another error around a known cause")
    }

    @Test
    fun `an interrupt, a defect or nothing is no answer`() {
        val safe = """{"_tag":"Fail","error":${T3Refusals.error(T3Refusals.cause("OrchestratorProjectionError", "x"))}}"""
        for (cause in listOf("", """{"_tag":"Die","defect":"x"}""", """{"_tag":"Interrupt","fiberId":1}""", """$safe,{"_tag":"Interrupt","fiberId":1}""", """$safe,{"_tag":"Die","defect":"x"}""")) {
            assertNull(replies.of("""{"_tag":"Failure","cause":[$cause]}"""), cause)
        }
    }

    @Test
    fun `success is success`() {
        assertEquals(Reply.Accepted(41), replies.of("""{"_tag":"Success","value":{"sequence":41}}"""))
    }
}
