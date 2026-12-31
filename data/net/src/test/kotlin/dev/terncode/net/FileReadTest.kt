package dev.terncode.net

import java.io.File
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** A file is read from where its player asks, at the address that the machine signed for it; only a picture has a limit. */
class FileReadTest {
    @TempDir
    lateinit var directory: Path
    private val rig = LinkRig()
    private var signed = 0
    private val whole = "0123456789".repeat(50_000)

    @AfterEach
    fun close() = rig.close()

    private fun open() {
        rig.open()
        rig.machine.onText = { peer, text ->
            val frame = Json.parseToJsonElement(text) as JsonObject
            if (frame["tag"]?.jsonPrimitive?.content == Flags.CREATE_ASSET) peer.send("""{"_tag":"Exit","requestId":${frame["id"]},"exit":{"_tag":"Success","value":{"relativeUrl":"/api/assets/sig-${++signed}/run.mp4","expiresAt":1}}}""")
        }
    }

    private fun parts(request: Asked): Told {
        val from = request.headers.getValue("range").removePrefix("bytes=").removeSuffix("-").toInt()
        return if (from >= whole.length) Told(416, "", mapOf("content-range" to "bytes */${whole.length}")) else Told(206, whole.substring(from), mapOf("content-range" to "bytes $from-${whole.length - 1}/${whole.length}"))
    }

    private fun read(from: Long, path: String? = null): FileAnswer = rig.answer { done -> rig.link.read("""{"_tag":"media-file"}""", path, from, done) }

    private fun FileAnswer.text(): String = (this as FileAnswer.Coming).part.let { p -> p.body.readAllBytes().decodeToString().also { p.end() } }

    @Test
    fun `any place of it is asked for without a token, and an address that ran out is renewed once`() {
        open()
        rig.handler = ::parts
        val first = read(0) as FileAnswer.Coming
        assertEquals(listOf(0L, whole.length.toLong()), listOf(first.part.from, first.part.total))
        assertEquals(whole, first.text())
        val sent = rig.machine.asked.last()
        assertEquals(listOf("GET", "/api/assets/sig-1/run.mp4"), listOf(sent.method, sent.path))
        assertNull(sent.headers["authorization"])
        assertNull(sent.headers["if-range"], "T3 sends all of it then")
        assertEquals(whole.takeLast(5), read(whole.length - 5L, first.path).text())
        assertEquals(1, signed, "the address is used again")
        rig.handler = { if ("sig-1" in it.path) Told(404) else parts(it) }
        val renewed = read(100, first.path) as FileAnswer.Coming
        assertEquals("/api/assets/sig-2/run.mp4", renewed.path)
        assertEquals(whole.substring(100), renewed.text())
        rig.handler = { Told(404) }
        assertEquals(FileAnswer.Refused, read(0, first.path))
        assertEquals(3, signed)
    }

    @Test
    fun `a refusal is told apart from a machine that has trouble, and no wrong part is taken`() {
        open()
        for ((told, answer) in listOf(
            Told(403) to FileAnswer.Refused,
            Told(302, "", mapOf("location" to "https://example.invalid/")) to FileAnswer.Refused,
            Told(206, "x", mapOf("content-range" to "bytes 11-11/20")) to FileAnswer.Refused,
            Told(206, "x") to FileAnswer.Refused,
            Told(416, "", mapOf("content-range" to "bytes */5")) to FileAnswer.Refused,
            Told(502) to FileAnswer.Failed,
            Told(200, silent = true) to FileAnswer.Failed,
        )) {
            rig.handler = { told }
            assertEquals(answer, read(10), "${told.status} ${told.headers}")
        }
        rig.handler = { Told(200, whole) }
        assertEquals(0L, (read(10) as FileAnswer.Coming).part.from, "all of it where a part was asked for")
    }

    @Test
    fun `a picture has at most 25 megabytes`() {
        open()
        val into = File(directory.toFile(), "got")
        for ((bytes, isThere) in listOf(MachineHttp.ASSET.bytes.toInt() to true, MachineHttp.ASSET.bytes.toInt() + 1 to false)) {
            val picture = "p".repeat(bytes)
            rig.handler = { Told(200, picture) }
            assertEquals(isThere, rig.answer<Boolean> { done -> rig.link.fetch("""{"_tag":"media-file"}""", into, done) })
        }
    }
}
