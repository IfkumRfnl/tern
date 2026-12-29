package dev.terncode.live

import dev.terncode.feature.composer.model.ComposerAction
import dev.terncode.feature.composer.model.ReachPhase
import dev.terncode.feature.composer.model.RunSettings
import dev.terncode.feature.composer.model.Access
import dev.terncode.feature.composer.model.ModelKey
import dev.terncode.feature.composer.model.ModelSelection
import dev.terncode.feature.composer.sync.ServerCatalog
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.protocol.decode.direct.DirectDecoder
import java.io.File
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** The machine's side of what T3's composer learned up to bd8b92385. */
class ComposerParityTest {
    @TempDir lateinit var directory: File
    private val rigs = ArrayList<Rig>()

    @AfterEach fun close() = rigs.forEach(Rig::close)

    private fun run(id: String, ordinal: Int, status: String, started: Boolean = true, more: String = "") =
        """{"id":"$id","threadId":"t","ordinal":$ordinal,"status":"$status","requestedAt":"2026-06-20T00:00:00.000Z"${if (started) ""","startedAt":"2026-06-20T00:00:00.000Z"""" else ""}$more}"""

    private fun projection(more: String) = DirectDecoder.threadSnapshot("""{"snapshotSequence":1,"projection":{"thread":{"id":"t"},$more}}""").projection

    @Test fun `a suggestion is for the last run that ran, and for no other`() {
        val said = PromptSuggestions.Said("r1", "Run the tests")
        fun offered(latest: String?, vararg runs: String) = PromptSuggestions.offered(said, projection(""""runs":[${runs.joinToString(",")}]""").runs, latest)
        val done = run("r1", 1, "completed")
        assertEquals("Run the tests", offered("r1", done))
        assertEquals("Run the tests", offered("r2", done, run("r2", 2, "cancelled", started = false)), "a steer")
        assertEquals("Run the tests", offered("r2", done, run("r2", 2, "rolled_back")), "a rewind")
        assertNull(offered("r2", done), "the thread has not heard of the last run yet")
        assertNull(offered("r2", done, run("r2", 2, "completed")))
        assertNull(offered("r1", run("r1", 1, "failed")))
    }

    @Test fun `a queued message moves by one among the user's own`() {
        fun queued(id: String, place: Int) = run("r-$id", place, "queued", started = false, more = ""","userMessageId":"$id","queuePosition":$place""")
        val p = projection(""""runs":[${queued("a", 1)},${queued("wake", 2)},${queued("b", 3)},${queued("c", 4)}],"messages":[{"id":"wake","threadId":"t","role":"user","text":"","notification":{"kind":"x"}}]""")
        fun move(id: String, up: Boolean) = QueueMoves.target(p.runs, p.messages, id, up)
        assertEquals(QueueMoves.Move("r-b", "r-a"), move("b", up = true))
        assertEquals(QueueMoves.Move("r-a", "r-c"), move("a", up = false))
        assertEquals(QueueMoves.Move("r-b", null), move("b", up = false))
        assertNull(move("a", up = true))
        assertNull(move("c", up = false))
        assertNull(move("gone", up = true))
    }

    private fun window(sequence: Int, handoff: Boolean, request: String, answers: String) =
        """{"kind":"snapshot","snapshotSequence":$sequence,"projection":{"thread":{"id":"t","projectId":"p","title":"T t","modelSelection":{"instanceId":"ternFake","model":"tern-fast"},"runtimeMode":"approval-required","createdAt":"2026-06-01T00:00:00.000Z","updatedAt":"2026-06-20T00:00:00.000Z"},"runs":[${run("r1", 1, "completed", more = ""","providerThreadId":"pt"""")}],"providerThreads":[{"id":"pt","appThreadId":"t","providerSessionId":"ps"}],"providerSessions":[{"id":"ps","providerInstanceId":"ternFake","status":"ready","capabilities":{"threads":{"canForkThread":true,"canForkFromTurn":false},"identity":{"nativeThreadIds":"strong"},"context":{"supportsFullThreadHandoff":$handoff}}}],"messages":[],"runtimeRequests":[{"id":"q1","kind":"user_input","status":"$request","createdAt":"2026-06-20T00:00:00.000Z"$answers}],"turnItems":[$REPLY],"visibleTurnItems":[{"position":0,"visibility":"local","sourceThreadId":"t","sourceItemId":"i1","item":$REPLY}],"updatedAt":"u"},"hasMoreHistory":false}"""

    @Test fun `fork is offered where the machine can, and goes from the last reply, and an answered question is not unanswered`() {
        val rig = Rig(directory).also { rigs += it }.bring()
        rig.until("ready") { rig.machine.isOnline }
        val composer = rig.onMain { LiveComposer(rig.backend, ThreadKey("env", "t")) }
        val opened = ArrayList<ThreadKey>()
        composer.opened = { opened += it }
        rig.until("looked at") { "t" in rig.played.threads }
        fun offers() = composer.state.value.suggest.commands.any { it.name == "fork" }
        rig.played.thread("t", window(5, handoff = false, request = "resolved", answers = ""","answers":{"x":"y"}"""), PlayedMachine.SYNCED)
        rig.until("live") { composer.state.value.thread.reach.phase == ReachPhase.Live }
        assertFalse(offers(), "its provider cannot")
        assertEquals(emptySet<String>(), composer.state.value.thread.unanswered)
        assertNull(composer.state.value.thread.secrets, "an older machine keeps none")
        var done: Boolean? = null
        rig.onMain { composer.dispatch(ComposerAction.ForkLatest { done = it }) }
        assertEquals(false, done)
        rig.played.thread("t", window(6, handoff = true, request = "expired", answers = ""))
        rig.until("offered") { offers() }
        assertEquals(setOf("q1"), composer.state.value.thread.unanswered)
        rig.onMain { composer.dispatch(ComposerAction.ForkLatest { done = it }) }
        assertEquals(true, done)
        rig.until("opened") { opened.size == 1 }
        rig.until("sent") { rig.played.sent.any { "thread.fork" in it.command.payload } }
        val sent = rig.played.sent.single { "thread.fork" in it.command.payload }.command.payload
        assertTrue(""""sourceThreadId":"t"""" in sent && """"runId":"r1"""" in sent && opened.single().threadId in sent, sent)
    }

    @Test fun `a skill's instructions come without its description, whole or not at all`() {
        fun of(text: String, more: String = "") = ComposerDesk.instructions(Json.parseToJsonElement("""{"contents":${Json.encodeToString(text)}$more}"""))
        assertEquals("Do it.\n---\nWell.", of("---\nname: x\n---\n\nDo it.\n---\nWell.\n"))
        assertEquals("--- not closed", of("--- not closed"))
        assertNull(of("---\nname: x\n---\n"))
        assertNull(of("Half", ""","truncated":true"""))
        assertNull(of("", ""","exists":false"""))
    }

    @Test fun `the phone's own default gives way when it was hidden here`() {
        val server = ServerCatalog.EMPTY.after(ServerCatalog.parse(PlayedMachine.CONFIG))
        val choices = Choices(directory, Runnable::run)
        fun key() = choices.defaults("env", server).model.key
        val deep = ModelKey("ternFake", "tern-deep")
        val fast = ModelKey("ternFake", "tern-fast")
        choices.default("env", RunSettings(ModelSelection("ternFake", "tern-deep"), Access.Ask))
        assertEquals(deep, key())
        choices.hide("env", deep, true)
        assertEquals(fast, key())
        choices.hide("env", deep, false)
        choices.default("env", RunSettings(ModelSelection("ternFake", "tern-fast"), Access.Ask))
        choices.hide("env", fast, true)
        assertEquals(deep, key(), "the machine's own default is hidden here too")
    }

    @Test fun `a title never ends in half an emoji`() {
        val words = "a".repeat(58) + "👩‍💻 more"
        assertEquals("a".repeat(58), cutTitle(words))
        assertEquals("b".repeat(60), cutTitle("b".repeat(70)))
    }

    private companion object {
        const val REPLY = """{"id":"i1","threadId":"t","runId":"r1","providerThreadId":"pt","ordinal":1,"status":"completed","updatedAt":"2026-06-20T00:00:00.000Z","type":"assistant_message","messageId":"m1","text":"Done.","streaming":false}"""
    }
}
