package dev.terncode.live

import java.io.InputStream
import java.net.URL
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A large video on the web is played from what the player asks for, in its order: a wrong byte is a broken picture. */
class WebStreamTest {
    private val video = ByteArray(3 * WebStream.PIECE + 1000) { (it * 31 + it / 7).toByte() }

    private fun all(s: WebStream, from: Int, to: Int): ByteArray {
        val out = ByteArray(to - from)
        var n = 0
        while (n < out.size) n += s.read((from + n).toLong(), out, n, minOf(5000, out.size - n)).also { assertTrue(it > 0, "at ${from + n}") }
        return out
    }

    /** Ends early, as a connection that is lost. */
    private class Broken(private val of: InputStream, private var left: Int) : InputStream() {
        override fun read() = throw UnsupportedOperationException()
        override fun read(b: ByteArray, off: Int, len: Int) = if (left <= 0) -1 else of.read(b, off, minOf(len, left)).also { left -= it }
    }

    @Test
    fun `the end is read before the start, a lost connection is made again, and a server without parts will do`() {
        for (sendsParts in listOf(true, false)) {
            val asked = ArrayList<Long>()
            val s = WebStream({ from ->
                asked += from
                val at = if (sendsParts) from.toInt() else 0
                val body = video.inputStream(at, video.size - at) as InputStream
                WebFetch.Fetched("video/mp4", if (asked.size == 1) Broken(body, 100) else body, total = video.size.toLong(), from = at.toLong())
            }, Runnable::run)
            assertEquals(video.size.toLong(), s.size())
            assertArrayEquals(video.copyOfRange(video.size - 1500, video.size), all(s, video.size - 1500, video.size))
            assertArrayEquals(video, all(s, 0, video.size))
            assertEquals(-1, s.read(video.size.toLong(), ByteArray(10), 0, 10))
            assertTrue(asked.size <= 4, "asked $asked")
            s.close()
            assertEquals(-1, s.read(0, ByteArray(10), 0, 10))
        }
    }

    @Test
    fun `it is guarded at every request, and only a video is played`() {
        fun web(type: String, moved: String? = null) = WebFetch(isPublic = { it != "home.example.org" }, part = { url: URL, from ->
            if (moved != null && url.path == "/a.mp4") WebFetch.Fetched("", null, moved) else WebFetch.Fetched(type, "mp4".byteInputStream(), from = from)
        })
        assertEquals(7L, web("video/mp4").video("https://example.com/a.mp4", 7)?.from)
        assertNull(web("text/html").video("https://example.com/a.mp4", 0))
        assertNull(web("video/mp4", moved = "https://home.example.org/b.mp4").video("https://example.com/a.mp4", 0))
        assertNull(web("video/mp4", moved = "http://192.0.2.1/b.mp4").video("https://example.com/a.mp4", 0))
        assertEquals(100L to 1234L, WebFetch.rangeOf("bytes 100-199/1234"))
        assertEquals(0L to -1L, WebFetch.rangeOf("bytes 0-/*"))
    }
}
