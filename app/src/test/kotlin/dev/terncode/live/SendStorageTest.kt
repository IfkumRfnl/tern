package dev.terncode.live

import dev.terncode.feature.composer.model.Draft
import dev.terncode.feature.composer.model.OutgoingMessage
import dev.terncode.feature.composer.model.SendState
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.net.Uploaded
import java.io.File
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class SendStorageTest {
    @TempDir lateinit var directory: Path
    private val key = ThreadKey("env", "t")
    private val transfers = PlayedUploads()

    /** The draft file is on disk. Prevent replacing the index when the message takes it. */
    private fun Rig.message(field: String): OutgoingMessage {
        val desk = backend.attachments
        desk.target(field, "env")
        desk.add(field, listOf({ Picked("notes.txt", "text/plain") { "notes".byteInputStream() } }))
        until("upload") { transfers.jobs.size == 1 }
        val blocked = File(this.directory, "attached/index.new")
        until("index can be blocked") { blocked.mkdir() }
        File(blocked, "keep").writeText("busy")
        onSync { transfers.jobs.single().done(Uploaded.Done("file-id")) }
        until("uploaded") { desk[field].singleOrNull()?.remoteId == "file-id" }
        val files = desk.take(field, "mid", desk[field], "env")
        assertEquals("file-id", files.single().remoteId)
        return OutgoingMessage("mid", Draft("Read this"), files)
    }

    private fun unblock() {
        val blocked = directory.resolve("attached/index.new").toFile()
        assertTrue(File(blocked, "keep").delete())
        // A pending write can remove the now empty directory too.
        blocked.delete()
    }

    @Test
    fun `a message waits for durable file ownership and can be retried with the same file`() {
        Rig(directory.toFile(), uploads = transfers).live(PlayedMachine.row("t")).use { rig ->
            val sends = rig.backend.sends(key)
            sends.send(rig.message(Drafts.key("env", "t")), SendWith())
            rig.until("send result") { rig.played.sent.isNotEmpty() || sends.waiting.singleOrNull()?.state == SendState.NotSent }
            assertTrue(rig.played.sent.isEmpty(), "a file still belongs to the draft on disk")
            assertTrue(rig.onSync { rig.machine.commands("t") }.isEmpty())
            unblock()
            assertTrue(sends.again("mid"))
            rig.until("sent once") { rig.played.sent.isNotEmpty() }
            val command = rig.played.sent.single().command
            assertEquals("mid", command.messageId)
            assertTrue("file-id" in command.payload)
            assertEquals(1, transfers.jobs.size)
        }
    }

    @Test
    fun `an offline launch never queues a file that would come back in the new thread field`() {
        Rig(directory.toFile(), uploads = transfers).live(PlayedMachine.row("other")).use { rig ->
            val sends = rig.backend.sends(key)
            val message = rig.message(Drafts.NEW)
            rig.played.lose(comesBack = false)
            rig.until("offline") { rig.backend.inbox.environment("env")?.link?.online == false }
            sends.launchOnline(JsonObject(emptyMap()), null, "/work", message)
            rig.until("launch result") { rig.backend.unsent.state("mid") == LaunchState.Queued || sends.waiting.singleOrNull()?.state == SendState.NotSent }
            assertEquals(LaunchState.Absent, rig.backend.unsent.state("mid"), "a restart could give this file to the next new thread")
            unblock()
            assertTrue(sends.again("mid"))
            rig.until("queued") { rig.backend.unsent.state("mid") == LaunchState.Queued }
            assertTrue(rig.played.sent.isEmpty())
            assertEquals("file-id", rig.backend.attachments.of("mid").single().remoteId)
        }
    }

    @Test
    fun `taking back a message without space for its words preserves retry options`() {
        val outbox = PlayedOutbox().also { it.isFull = true }
        Rig(directory.toFile(), outbox).bring().use { rig ->
            rig.until("ready") { rig.machine.isOnline }
            val block = directory.resolve("words").toFile()
            block.writeText("busy")
            val sends = rig.backend.sends(key)
            val context = Json.parseToJsonElement("""{"version":1,"records":[]}""").jsonObject
            sends.send(OutgoingMessage("mid", Draft("Read this")), SendWith(fresh = true, context = context))
            rig.until("not sent") { sends.waiting.singleOrNull()?.state == SendState.NotSent }
            assertTrue(rig.onSync { sends.takeBack("mid", rig.machine) })
            assertEquals(SendState.NotSent, sends.waiting.single().state)
            outbox.isFull = false
            assertTrue(sends.again("mid"))
            rig.until("sent") { rig.played.sent.isNotEmpty() }
            val payload = Json.parseToJsonElement(rig.played.sent.single().command.payload).jsonObject
            assertEquals(context, payload["context"])
            assertEquals("true", payload["freshContext"].toString())
        }
    }
}
