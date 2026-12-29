package dev.terncode.live

import dev.terncode.feature.thread.view.AttachmentMark
import dev.terncode.feature.thread.view.PictureMarks
import java.io.File
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** A video of a message is asked for as T3 asks for it, fetched once, and its copies on the phone stay within their bound. */
class VideoDeskTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `each video asks the machine for what T3 asks, and one on the web never asks it`() {
        val asked = CopyOnWriteArrayList<JsonObject>()
        val web = CopyOnWriteArrayList<String>()
        val desk = VideoDesk(
            VideoPorts(
                File(directory.toFile(), "videos"),
                fetch = { _, resource, into -> asked += resource; into.writeText("mp4"); true },
                web = { url, into, _ -> web += url; into.writeText("mp4"); true },
            ),
        )
        val attachment = AttachmentMark("att-1", "clip.mov", image = false)
        val written = PictureMarks.ofMarkdown("demo/run.mp4", "thread-1", "/repo")!!
        val onWeb = PictureMarks.ofMarkdown("https://example.com/v/demo.webm", "thread-1", "/repo")!!
        runBlocking {
            assertNotNull(desk.file("env", attachment))
            assertNotNull(desk.file("env", attachment), "the second time from the phone")
            assertNotNull(desk.file("env", written))
            assertNotNull(desk.file("env", onWeb))
        }
        assertEquals(
            listOf(
                """{"_tag":"attachment","attachmentId":"att-1","fileName":"clip.mov","mimeType":"video/quicktime"}""",
                """{"_tag":"media-file","threadId":"thread-1","path":"/repo/demo/run.mp4","disposition":"attachment","hostOnly":true}""",
            ),
            asked.map { it.toString() },
        )
        assertEquals(listOf("https://example.com/v/demo.webm"), web)
    }

    @Test
    fun `the copies on the phone keep within their bound, the newest stays`() {
        val folder = File(directory.toFile(), "videos")
        val desk = VideoDesk(
            VideoPorts(folder, fetch = { _, _, into -> into.writeBytes(ByteArray(60)); true }, web = { _, _, _ -> false }, most = 100),
        )
        val files = runBlocking {
            (1..3).map { n ->
                desk.file("env", AttachmentMark("att-$n", "clip$n.mp4", image = false))!!.also { it.setLastModified(1_000L * n) }
            }
        }
        assertTrue(files.last().exists(), "the one just fetched stays")
        assertTrue(desk.size() <= 100, "no more than the bound: ${desk.size()}")
        assertTrue(!files.first().exists(), "the oldest went")
    }
}
