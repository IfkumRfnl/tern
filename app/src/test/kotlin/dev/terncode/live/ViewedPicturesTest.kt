package dev.terncode.live

import dev.terncode.feature.thread.view.AttachmentMark
import dev.terncode.feature.thread.view.ViewedPicture
import java.io.File
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** T3 #48920: a tool's picture no longer comes with bytes; it is fetched by its thread and path, as a file of the workspace. */
class ViewedPicturesTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `a picture a tool opened comes by its path, once, and never as an upload`() {
        val asked = CopyOnWriteArrayList<Pair<String, JsonObject>>()
        val uploads = CopyOnWriteArrayList<String>()
        val decoded = CopyOnWriteArrayList<String>()
        val ports = PicturePorts(
            File(directory.toFile(), "pics"),
            on = { _, missing, _ -> uploads += "asked"; missing() },
            decode = { file, _ -> decoded += file.readText(); null },
            fetch = { env, resource, into -> asked += env to resource; into.writeText("png"); true },
        )
        val mark = ViewedPicture.mark("thread-1", "/repo/shots/a.png ")
        runBlocking { PictureDesk(ports).of("env").load(mark, 64) }
        assertEquals(
            listOf("env" to mediaFile("thread-1", "/repo/shots/a.png ")),
            asked,
        )
        assertEquals("""{"_tag":"media-file","threadId":"thread-1","path":"/repo/shots/a.png ","disposition":"attachment"}""", asked.single().second.toString())
        assertEquals(listOf("png"), decoded)
        assertTrue(uploads.isEmpty())
        val failing = PicturePorts(File(directory.toFile(), "none"), on = { _, missing, _ -> missing() }, fetch = { _, _, _ -> false })
        runBlocking { assertEquals(null, PictureDesk(failing).of("env").load(mark, 64)) }
        assertTrue(File(directory.toFile(), "none").walk().none { it.isFile }, "nothing half is kept")
        runBlocking { PictureDesk(ports).of("env").load(AttachmentMark("att-1", "a.png", true), 64) }
        assertEquals(listOf("asked"), uploads, "an attachment is an upload")
    }
}
