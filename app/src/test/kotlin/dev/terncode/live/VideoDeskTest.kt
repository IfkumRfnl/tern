package dev.terncode.live

import dev.terncode.calls.FileRefused
import dev.terncode.calls.RemoteFile
import dev.terncode.feature.thread.view.AttachmentMark
import dev.terncode.feature.thread.view.PictureMarks
import java.io.File
import java.io.InputStream
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** A video of the machine's is asked for as T3 asks for it and played as it comes, however large; one on the web never asks the machine. */
class VideoDeskTest {
    @TempDir
    lateinit var directory: Path

    /** One byte more than a picture may have. */
    private val size = (25L shl 20) + 1

    private fun byteAt(i: Long) = (i * 31 + i / 251).toByte()

    private inner class Video(private var at: Long) : InputStream() {
        override fun read() = throw UnsupportedOperationException()
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = minOf(len.toLong(), size - at).toInt()
            if (n <= 0) return -1
            for (i in 0 until n) b[off + i] = byteAt(at + i)
            at += n
            return n
        }
    }

    private fun machine(open: (Long) -> RemoteFile.Part) = object : RemoteFile {
        override fun open(at: Long) = open(at)
        override fun close() = Unit
    }

    @Test
    fun `a video of the machine is asked for as T3 asks, and any part of a large one comes without a copy`() {
        val asked = CopyOnWriteArrayList<JsonObject>()
        val folder = File(directory.toFile(), "videos")
        val desk = VideoDesk(VideoPorts(folder, file = { _, resource -> asked += resource; machine { RemoteFile.Part(it, size, Video(it)) } }, web = { _, _, _ -> error("not on the web") }))
        val attachment = AttachmentMark("att-1", "clip.mov", image = false)
        val written = PictureMarks.ofMarkdown("demo/run.mp4", "thread-1", "/repo")!!
        for (video in listOf(attachment, written)) {
            assertNull(runBlocking { desk.file("env", video) })
            val bytes = desk.stream("env", video)!!.open()
            assertEquals(size, bytes.size())
            for (place in listOf(size - 1, 0L, size / 2)) {
                val got = ByteArray(1)
                assertEquals(1, bytes.read(place, got, 0, 1))
                assertEquals(byteAt(place), got[0], "at $place")
            }
            assertNull(bytes.trouble)
            bytes.close()
        }
        assertEquals(
            listOf(
                """{"_tag":"attachment","attachmentId":"att-1","fileName":"clip.mov","mimeType":"video/quicktime"}""",
                """{"_tag":"media-file","threadId":"thread-1","path":"/repo/demo/run.mp4","disposition":"attachment","hostOnly":true}""",
            ),
            asked.map { it.toString() },
        )
        assertEquals(0, desk.size(), "nothing is kept")
    }

    @Test
    fun `one that does not come says why, and one the machine may not read is tried on the web`() {
        val video = AttachmentMark("att-1", "clip.mp4", image = false)
        fun trouble(open: (Long) -> RemoteFile.Part): String? = VideoDesk(VideoPorts(directory.toFile(), { _, _ -> machine(open) }, { "Desk" })).stream("env", video)!!.open().let { bytes ->
            assertEquals(-1, bytes.read(WebStream.PIECE.toLong(), ByteArray(1), 0, 1))
            bytes.trouble
        }
        assertTrue("Desk cannot read" in trouble { throw FileRefused() }!!)
        assertTrue("connection to Desk" in trouble { throw java.io.IOException() }!!)
        // It was written anew while it was watched.
        var length = size
        val changed = WebStream.ofMachine(machine { RemoteFile.Part(it, length--, Video(it)) }, { "Desk" })
        assertEquals(size, changed.size())
        assertEquals(-1, changed.read(size / 2, ByteArray(1), 0, 1))
        assertNotNull(changed.trouble)

        val inPull = PictureMarks.web("https://github.com/user-attachments/assets/0a1b", "clip.mp4", video = true)!!
        val web = CopyOnWriteArrayList<String>()
        val desk = VideoDesk(VideoPorts(directory.toFile(), { _, _ -> machine { throw FileRefused() } }, part = { url, from -> web += url; WebFetch.Fetched("video/mp4", Video(from), total = size, from = from) }))
        val bytes = desk.stream("env", inPull, ForgePlace("/repo", "a/b"))!!.open()
        assertEquals(size, bytes.size())
        assertEquals(1, bytes.read(size - 1, ByteArray(1), 0, 1))
        assertNull(bytes.trouble)
        assertEquals(2, web.size)
    }

    @Test
    fun `a small one on the web is fetched once by the phone, and the copies keep within their bound`() {
        val folder = File(directory.toFile(), "videos")
        val web = CopyOnWriteArrayList<String>()
        val desk = VideoDesk(VideoPorts(folder, file = { _, _ -> error("the machine is not asked") }, web = { url, into, _ -> web += url; into.writeBytes(ByteArray(60)); true }, most = 100))
        val files = runBlocking {
            (1..3).map { n ->
                val video = PictureMarks.ofMarkdown("https://example.com/v/$n.webm", "thread-1", "/repo")!!
                assertNotNull(desk.file("env", video))
                desk.file("env", video)!!.also { it.setLastModified(1_000L * n) }
            }
        }
        assertEquals((1..3).map { "https://example.com/v/$it.webm" }, web)
        assertTrue(files.last().exists(), "the one just fetched stays")
        assertTrue(desk.size() <= 100, "no more than the bound: ${desk.size()}")
        assertTrue(!files.first().exists(), "the oldest went")
    }
}
