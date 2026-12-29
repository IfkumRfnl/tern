package dev.terncode.live

import dev.terncode.feature.thread.view.PictureMarks
import java.io.File
import java.nio.file.Path
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** What the machine is asked for to show a picture that is no attachment, as T3 asks `assets.createUrl`; and a `data:` picture asks nothing. */
class PictureResourcesTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `each kind asks for its own resource`() {
        assertEquals(
            """{"_tag":"media-file","threadId":"t","path":"/repo/a b.png ","disposition":"attachment","hostOnly":true}""",
            PictureResources.of(PictureMarks.media("t", "/repo/a b.png ", hostOnly = true)).toString(),
        )
        assertEquals("""{"_tag":"tool-output-image","threadId":"t","itemId":"item-1","index":3}""", PictureResources.of(PictureMarks.output("t", "item-1", 3)).toString())
        assertEquals("""{"_tag":"native-app-icon","app":{"_tag":"app-id","appId":"com.example.app"}}""", PictureResources.of(PictureMarks.app("com.example.app", "")).toString())
        assertEquals("""{"_tag":"native-app-icon","app":{"_tag":"display-name","displayName":"Notes"}}""", PictureResources.of(PictureMarks.app("", "Notes")).toString())
        assertEquals(
            """{"_tag":"draft-workspace-file","cwd":"/repo","path":"/repo/docs/a.png","disposition":"attachment"}""",
            PictureResources.of(PictureMarks.folder("/repo", "/repo/docs/a.png")).toString(),
        )
    }

    @Test
    fun `a tool's picture is fetched by its place, and a data picture from itself`() {
        val asked = CopyOnWriteArrayList<JsonObject>()
        val decoded = CopyOnWriteArrayList<ByteArray>()
        val ports = PicturePorts(
            File(directory.toFile(), "pics"),
            on = { _, missing, _ -> missing() },
            decode = { file, _ -> decoded += file.readBytes(); null },
            fetch = { _, resource, into -> asked += resource; into.writeText("png"); true },
        )
        val desk = PictureDesk(ports).of("env")
        runBlocking { desk.load(PictureMarks.output("t", "item-1", 0), 64) }
        assertEquals("tool-output-image", asked.single()["_tag"].toString().trim('"'))
        val bytes = byteArrayOf(1, 2, 3, 4)
        val inline = PictureMarks.inline("data:image/png;base64," + Base64.getEncoder().encodeToString(bytes))!!
        runBlocking { desk.load(inline, 64) }
        assertEquals(1, asked.size, "nothing is fetched for a data picture")
        assertArrayEquals(bytes, decoded.last())
    }

    @Test
    fun `a picture written at a web address comes through the web fetcher, never the machine`() {
        val asked = CopyOnWriteArrayList<JsonObject>()
        val web = CopyOnWriteArrayList<String>()
        val ports = PicturePorts(
            File(directory.toFile(), "pics"),
            on = { _, missing, _ -> missing() },
            decode = { _, _ -> null },
            fetch = { _, resource, into -> asked += resource; into.writeText("png"); true },
            web = { url, into -> web += url; into.writeText("png"); true },
        )
        val desk = PictureDesk(ports).of("env")
        runBlocking {
            desk.load(PictureMarks.ofMarkdown("https://example.com/shot.png", "t", "/repo")!!, 64)
            desk.load(PictureMarks.ofMarkdown("//example.com/b", "t", "/repo")!!, 64)
        }
        assertEquals(listOf("https://example.com/shot.png", "https://example.com/b"), web)
        assertTrue(asked.isEmpty(), "the machine is not asked")
    }

    @Test
    fun `a pull request's private media go through the machine, and the phone's own fetch when it will not`() {
        val asked = CopyOnWriteArrayList<JsonObject>()
        val web = CopyOnWriteArrayList<String>()
        var signs = true
        val ports = PicturePorts(
            File(directory.toFile(), "pics"),
            on = { _, missing, _ -> missing() },
            decode = { _, _ -> null },
            fetch = { _, resource, into -> asked += resource; if (signs) into.writeText("png"); signs },
            web = { url, into -> web += url; into.writeText("png"); true },
        )
        val desk = PictureDesk(ports).of("env", ForgePlace("/repo ", "acme/rocket"))
        runBlocking {
            desk.load(PictureMarks.ofDirect("https://github.com/user-attachments/assets/abc-123")!!, 64)
            desk.load(PictureMarks.ofDirect("https://github.com/acme/rocket/blob/main/docs/a.png")!!, 64)
            desk.load(PictureMarks.ofDirect("https://example.com/public.png")!!, 64)
            signs = false
            desk.load(PictureMarks.ofDirect("https://raw.githubusercontent.com/acme/rocket/main/b.png")!!, 64)
        }
        assertEquals(
            listOf(
                """{"_tag":"github-media","cwd":"/repo ","url":"https://github.com/user-attachments/assets/abc-123","repository":"acme/rocket"}""",
                """{"_tag":"github-media","cwd":"/repo ","url":"https://raw.githubusercontent.com/acme/rocket/main/docs/a.png","repository":"acme/rocket"}""",
                """{"_tag":"github-media","cwd":"/repo ","url":"https://raw.githubusercontent.com/acme/rocket/main/b.png","repository":"acme/rocket"}""",
            ),
            asked.map { it.toString() },
        )
        assertEquals(listOf("https://example.com/public.png", "https://raw.githubusercontent.com/acme/rocket/main/b.png"), web)
    }

    @Test
    fun `a long mark has a short key`() {
        val inline = PictureMarks.inline("data:image/png;base64," + "A".repeat(100_000))!!
        assertTrue(PictureResources.keyOf(inline).length < 200)
        val short = PictureMarks.output("t", "i", 0)
        assertEquals(short.id, PictureResources.keyOf(short))
    }
}
