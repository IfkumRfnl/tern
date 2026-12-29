package dev.terncode.live

import dev.terncode.feature.composer.model.ComposerAction
import dev.terncode.feature.composer.model.ContextReferences
import dev.terncode.feature.composer.model.Draft
import dev.terncode.feature.composer.model.ModelSelection
import dev.terncode.feature.composer.model.OutgoingMessage
import dev.terncode.feature.composer.model.SendState
import dev.terncode.feature.composer.sync.Payloads
import dev.terncode.feature.inbox.model.ThreadKey
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** A message that the outbox could not take goes again as it was to go at the tap, not as the composer stands by then. */
class SendAgainTest {
    @TempDir
    lateinit var directory: Path

    private val key = ThreadKey("env", "t")

    private fun rig(name: String, outbox: PlayedOutbox) = Rig(directory.resolve(name).toFile().also { it.mkdirs() }, outbox).bring().also { it.until("ready") { it.machine.isOnline } }

    private fun Rig.payloads(): List<JsonObject> = played.sent.map { Json.parseToJsonElement(it.command.payload).jsonObject }

    private fun fresh(isFull: Boolean): JsonObject {
        val outbox = PlayedOutbox()
        return rig("fresh-$isFull", outbox).use { rig ->
            val c = rig.onMain { LiveComposer(rig.backend, key) }
            rig.until("watching") { "t" in rig.played.threads }
            rig.machine.configured(PlayedMachine.CONFIG.replace(""""environmentId":"env"""", """"environmentId":"env","capabilities":{"freshContext":true}"""))
            rig.played.thread("t", PlayedMachine.window("t", run = "r1").replace(""""status":"running"""", """"status":"completed""""), PlayedMachine.SYNCED)
            rig.until("a fresh session can be had") { LocalCommands.freshOffered(rig.backend, "env", true, false) }
            rig.settle()
            outbox.isFull = isFull
            rig.onMain {
                c.dispatch(ComposerAction.FreshSession)
                rig.backend.contexts.add(key, ContextPiece("environment_x", "Made up", ContextReferences.environment("x", "Made up")))
                c.dispatch(ComposerAction.Send(OutgoingMessage("mid", Draft("Look at this"))))
            }
            if (isFull) {
                rig.until("not sent") { c.state.value.outgoing.singleOrNull()?.state == SendState.NotSent }
                assertTrue(rig.played.sent.isEmpty())
                outbox.isFull = false
                rig.onMain { c.dispatch(ComposerAction.Retry("mid")) }
            }
            rig.until("sent") { rig.played.sent.size == 1 }
            rig.onMain { c.close() }
            rig.payloads().single()
        }
    }

    @Test
    fun `its context and its fresh session go along`() {
        val first = fresh(isFull = false)
        val again = fresh(isFull = true)
        assertNotNull(first["context"])
        assertEquals("true", first["freshContext"].toString())
        for (name in listOf("text", "messageId", "context", "freshContext", "modelSelection")) assertEquals(first[name], again[name], name)
    }

    @Test
    fun `its model and its compaction go along, and the compaction once`() {
        val outbox = PlayedOutbox().also { it.isFull = true }
        rig("compact", outbox).use { rig ->
            val sends = rig.backend.sends(key)
            sends.send(OutgoingMessage("mid", Draft("Go on")), SendWith(ModelSelection("ternFake", "tern-slow"), compactFirst = true))
            repeat(2) {
                rig.until("not sent") { sends.waiting.singleOrNull()?.state == SendState.NotSent }
                if (it == 0) assertTrue(sends.again("mid"))
            }
            outbox.isFull = false
            assertTrue(sends.again("mid"))
            rig.until("taken") { sends.waiting.isEmpty() }
            val all = rig.onSync { rig.machine.commands("t") }.map { Json.parseToJsonElement(it.command.payload).jsonObject }
            assertEquals(listOf("\"/compact\"", "\"Go on\""), all.map { it["text"].toString() })
            for (p in all) assertTrue("tern-slow" in p["modelSelection"].toString()) { p.toString() }
        }
    }

    @Test
    fun `the first message of a new thread keeps its context`() {
        val outbox = PlayedOutbox().also { it.isFull = true }
        rig("new", outbox).use { rig ->
            val sends = rig.backend.sends(key)
            val context = Json.parseToJsonElement("""{"version":1,"records":[]}""").jsonObject
            sends.launch(Payloads.fork("t", "other", null, "Side chat", sideChat = true), OutgoingMessage("mid", Draft("Why?")), context = context)
            rig.until("not sent") { sends.waiting.singleOrNull()?.state == SendState.NotSent }
            outbox.isFull = false
            assertTrue(sends.again("mid"))
            rig.until("taken") { sends.waiting.isEmpty() }
            val message = rig.onSync { rig.machine.commands("t") }.single { it.command.messageId == "mid" }
            assertEquals(context, Json.parseToJsonElement(message.command.payload).jsonObject["context"])
        }
    }
}
