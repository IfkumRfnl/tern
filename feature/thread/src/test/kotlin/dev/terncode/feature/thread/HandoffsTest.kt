package dev.terncode.feature.thread

import dev.terncode.feature.thread.fake.Make
import dev.terncode.feature.thread.model.Handoff
import dev.terncode.feature.thread.model.HandoffEnd
import dev.terncode.feature.thread.model.Handoffs
import dev.terncode.protocol.model.HandoffItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** To whom a thread's context goes, and whether the next message hands it over at all. */
class HandoffsTest {
    private fun run(id: String, ordinal: Int, instance: String, model: String, vararg more: Pair<String, Any?>) =
        Make.run(id, "completed", "ordinal" to ordinal, "providerInstanceId" to instance, "modelSelection" to mapOf("instanceId" to instance, "model" to model), *more)

    private val providers = mapOf(
        "claude" to Handoffs.Provider("claudeAgent", "a"), "claude-work" to Handoffs.Provider("claudeAgent", "a"),
        "claude-far" to Handoffs.Provider("claudeAgent", "b"), "codex" to Handoffs.Provider("codex", null), "claude-new" to Handoffs.Provider("claudeAgent", null),
    )
    private val runs = listOf(run("r1", 1, "codex", "gpt"), run("r2", 2, "claude", "opus"))

    private fun pending(to: String, fresh: Boolean = false, all: List<dev.terncode.protocol.model.Run> = runs, aside: Boolean = false) =
        Handoffs.pending(all, HandoffEnd(to, "m"), fresh, { aside }, providers::get)

    @Test
    fun `another agent takes over, an account that shares the session and a fresh session do not`() {
        assertEquals(Handoff(listOf(HandoffEnd("claude", "opus")), HandoffEnd("codex", "m")), pending("codex"))
        assertEquals("claude-far", pending("claude-far")?.to?.instance)
        assertNull(pending("claude"))
        assertNull(pending("claude-work"))
        assertNull(pending("claude-new"), "its group is not told yet")
        assertNull(pending("codex", fresh = true))
        val fresh = runs + run("r3", 3, "claude", "opus", "status" to "queued", "startedAt" to null, "freshContext" to true)
        assertNull(pending("codex", all = fresh), "the session that is about to begin knows nothing of before")
        assertEquals("codex", pending("codex", all = fresh, aside = true)?.to?.instance)
        // The handoff to a run that is starting has its row already.
        val begun = runs + run("r3", 3, "codex", "gpt", "status" to "starting", "startedAt" to null, "contextHandoffId" to "h")
        assertNull(pending("codex", all = begun))
        assertNull(pending("codex", all = emptyList()))
    }

    @Test
    fun `a handoff that names no model has the one of the last run there before it`() {
        val item = Make.item("handoff", "h", "runId" to "r3", "contextHandoffId" to "x", "fromProviderInstanceIds" to listOf("codex"), "toProviderInstanceId" to "claude") as HandoffItem
        val all = listOf(run("r1", 1, "codex", "old"), run("r2", 2, "codex", "gpt"), run("r3", 3, "claude", "opus"), run("r4", 4, "codex", "later"))
        assertEquals(Handoff(listOf(HandoffEnd("codex", "gpt")), HandoffEnd("claude", "opus")), Handoffs.of(item, all))
    }
}
