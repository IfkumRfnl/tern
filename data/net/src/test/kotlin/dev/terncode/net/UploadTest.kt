package dev.terncode.net

import dev.terncode.sync.Cancellable
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/** A file goes to the address that the machine signed for it, and nothing but the file. */
class UploadTest {
    @TempDir
    lateinit var directory: Path
    private val rig = LinkRig()
    private val file by lazy { File(directory.toFile(), "f").apply { writeText("abc".repeat(40_000)) } }

    @AfterEach
    fun close() = rig.close()

    private val path = "/api/attachments/upload/claims.signature"

    private fun slots(exit: String) {
        rig.machine.onText = { peer, text ->
            val frame = kotlinx.serialization.json.Json.parseToJsonElement(text) as kotlinx.serialization.json.JsonObject
            if (frame["tag"]?.jsonPrimitive?.content == Flags.CREATE_UPLOAD) peer.send("""{"_tag":"Exit","requestId":${frame["id"]},"exit":$exit}""")
        }
    }

    private fun slot(id: String = "up-1", at: String = path) = """{"_tag":"Success","value":{"attachmentId":"$id","relativeUrl":"$at","expiresAt":1}}"""

    private fun upload(isImage: Boolean = false): Uploaded = rig.answer { done -> rig.link.upload(Upload(file, "log.txt", "text/plain", isImage), {}, done) }

    private fun released() = rig.peer().frames.filter { it["tag"]?.jsonPrimitive?.content == Flags.DELETE_UPLOAD }.map { it.getValue("payload").toString() }

    @Test
    fun `the file is announced with its size and sent whole, without a token`() {
        rig.open()
        slots(slot())
        rig.handler = { Told(204, "") }
        val told = CopyOnWriteArrayList<Int>()
        val answer = rig.answer<Uploaded> { done -> rig.link.upload(Upload(file, "log.txt", "text/plain", false), { told += it }, done) }
        assertEquals("up-1", (answer as Uploaded.Done).attachmentId)
        assertEquals("""{"type":"file","name":"log.txt","mimeType":"text/plain","sizeBytes":120000}""", rig.peer().request(Flags.CREATE_UPLOAD)!!.getValue("payload").toString())
        val sent = rig.machine.asked.last()
        assertEquals(listOf("POST", path, "120000", file.readText()), listOf(sent.method, sent.path, sent.headers["content-length"], sent.body))
        assertNull(sent.headers["authorization"])
        assertNull(sent.headers["dpop"])
        assertEquals(100, told.last())
        assertTrue(told.zipWithNext().all { (a, b) -> a < b })
        assertTrue(released().isEmpty())
    }

    @Test
    fun `a session that may not upload is told so, any other failure is tried again`() {
        rig.open()
        fun failure(tag: String) = """{"_tag":"Failure","cause":[{"_tag":"Fail","error":{"_tag":"$tag"}}]}"""
        slots(failure("EnvironmentAuthorizationError"))
        assertTrue(upload() is Uploaded.Refused)
        slots(failure("AttachmentUploadSigningKeyError"))
        assertEquals(Uploaded.Failed, upload())
    }

    @Test
    fun `what a machine says in plain words is told, and a gateway is no machine`() {
        rig.open()
        fun ask(told: Told): dev.terncode.calls.Answer {
            rig.handler = { told }
            return rig.answer { done -> rig.link.http("api/x", null, 5_000, done) }
        }
        val words = "The page's file picker is no longer open."
        assertEquals(words, (ask(Told(409, words, mapOf("content-type" to "text/plain"))) as dev.terncode.calls.Answer.Refused).words)
        assertTrue("404" in (ask(Told(404, "<html>no</html>", mapOf("content-type" to "text/html"))) as dev.terncode.calls.Answer.Refused).words)
        assertEquals(dev.terncode.calls.Answer.None, ask(Told(502, "bad gateway", mapOf("content-type" to "text/plain"))))
    }

    @Test
    fun `an address that is not for uploads is not used`() {
        rig.open()
        rig.handler = { Told(204, "") }
        val before = rig.machine.asked.size
        for (bad in listOf("https://example.invalid/x", "//example.invalid/api/attachments/upload/x", "/api/auth/x", "/api/attachments/upload/../x", "/api/attachments/upload/..", "/api/attachments/upload/a/b", "/api/attachments/upload/a?b=c")) {
            slots(slot(at = bad))
            assertEquals(Uploaded.Failed, upload(), bad)
        }
        slots(slot(id = "a/b"))
        assertEquals(Uploaded.Failed, upload())
        slots("""{"_tag":"Failure","cause":[]}""")
        assertEquals(Uploaded.Failed, upload())
        assertEquals(before, rig.machine.asked.size)
    }

    @Test
    fun `what did not arrive is released, once, and never sent twice`() {
        rig.open()
        slots(slot())
        for ((status, answer) in listOf(400 to Uploaded.Refused("Not accepted"), 409 to Uploaded.Refused("Not accepted"), 404 to Uploaded.Failed, 500 to Uploaded.Failed, 302 to Uploaded.Failed, 503 to Uploaded.Failed)) {
            val before = rig.machine.count(path)
            val released = released().size
            rig.handler = { Told(status, "no") }
            assertEquals(answer, upload(true), "$status")
            assertEquals(1, rig.machine.count(path) - before, "$status")
            rig.until("released") { released().size == released + 1 }
        }
        assertEquals("""{"attachmentId":"up-1"}""", released().last())
    }

    @Test
    fun `an attachment is fetched whole from where assets are, without a token, and nothing else is fetched`() {
        rig.open()
        fun asset(at: String) {
            rig.machine.onText = { peer, text ->
                val frame = kotlinx.serialization.json.Json.parseToJsonElement(text) as kotlinx.serialization.json.JsonObject
                if (frame["tag"]?.jsonPrimitive?.content == Flags.CREATE_ASSET) peer.send("""{"_tag":"Exit","requestId":${frame["id"]},"exit":{"_tag":"Success","value":{"relativeUrl":"$at","expiresAt":1}}}""")
            }
        }
        val into = File(directory.toFile(), "got")
        fun get(): Boolean = rig.answer { done -> rig.link.download("a-1", " x.png ", into, done) }
        rig.handler = { Told(200, "picture ".repeat(10_000)) }
        asset("/api/assets/claims.sig/x%20y.png")
        assertTrue(get())
        assertEquals("picture ".repeat(10_000), into.readText())
        assertEquals("""{"resource":{"_tag":"attachment","attachmentId":"a-1","fileName":"x.png"}}""", rig.peer().request(Flags.CREATE_ASSET)!!.getValue("payload").toString())
        assertNull(rig.machine.asked.last().headers["authorization"])
        val before = rig.machine.asked.size
        for (bad in listOf("https://example.invalid/api/assets/a/b", "//x/api/assets/a/b", "/api/assets/../b", "/api/assets/a/..", "/api/assets/a/%2e%2e", "/api/assets/a/b/c", "/api/auth/x", "/api/assets/a/b?c=d")) {
            asset(bad)
            assertTrue(!get(), bad)
        }
        assertEquals(before, rig.machine.asked.size)
        asset("/api/assets/a/b")
        for (answer in listOf(Told(404, "no"), Told(302, "", mapOf("location" to "https://example.invalid")), Told(200, ""), Told(200, silent = true))) {
            rig.handler = { answer }
            assertTrue(!get(), "${answer.status}")
        }
    }

    @Test
    fun `let go of, it is released and nobody is told`() {
        rig.open()
        var job: Cancellable? = null
        rig.machine.onText = { peer, text ->
            val frame = kotlinx.serialization.json.Json.parseToJsonElement(text) as kotlinx.serialization.json.JsonObject
            if (frame["tag"]?.jsonPrimitive?.content == Flags.CREATE_UPLOAD) {
                rig.on { job!!.cancel() }
                peer.send("""{"_tag":"Exit","requestId":${frame["id"]},"exit":${slot()}}""")
            }
        }
        val told = CopyOnWriteArrayList<Uploaded>()
        rig.on { job = rig.link.upload(Upload(file, "log.txt", "text/plain", false), {}) { told += it } }
        rig.until("released") { released().isNotEmpty() }
        rig.settle()
        assertTrue(told.isEmpty())
        assertEquals(0, rig.machine.count(path))
    }
}
