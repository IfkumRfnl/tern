package dev.terncode.live

import java.io.File
import java.net.URL
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** Avatars come from the web: only by https from a named host out on the internet, small, and once. Nothing here reaches a network. */
class WebPicturesTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `only https to a named host on the usual port`() {
        assertTrue(WebFetch.isAllowed("https://avatars.githubusercontent.com/u/1?v=4"))
        for (url in listOf(
            "http://avatars.githubusercontent.com/u/1", "https://192.0.2.1/a.png", "https://[::1]/a.png", "https://localhost/a.png",
            "https://printer.local/a.png", "https://intranet/a.png", "https://me:secret@example.com/a.png", "https://example.com:8443/a.png",
            "file:///sdcard/a.png", "data:image/png;base64,AAAA", "javascript:alert(1)", "not a url",
        )) assertFalse(WebFetch.isAllowed(url), url)
    }

    @Test
    fun `a picture comes once and is kept, and what is no picture or too large is not`() {
        val asked = CopyOnWriteArrayList<String>()
        val decoded = CopyOnWriteArrayList<String>()
        val pictures = WebPictures(
            File(directory.toFile(), "web"),
            get = { url ->
                asked += url.toString()
                when (url.path) {
                    "/big" -> WebFetch.Fetched("image/png", ByteArray(600 shl 10).inputStream())
                    "/page" -> WebFetch.Fetched("text/html", "<html>".byteInputStream())
                    "/svg" -> WebFetch.Fetched("image/svg+xml", "<svg/>".byteInputStream())
                    else -> WebFetch.Fetched("image/png", "png".byteInputStream())
                }
            },
            decode = { file, _ -> decoded += file.readText(); null },
            isPublic = { true },
        )
        runBlocking {
            pictures.load("https://example.com/a", 40)
            pictures.load("https://example.com/a", 40)
            assertNull(pictures.load("https://example.com/big", 40))
            assertNull(pictures.load("https://example.com/page", 40))
            assertNull(pictures.load("https://example.com/svg", 40))
        }
        assertEquals(listOf("https://example.com/a", "https://example.com/big", "https://example.com/page", "https://example.com/svg"), asked, "the second time from the phone")
        assertEquals(listOf("png", "png"), decoded)
        assertTrue(File(directory.toFile(), "web").listFiles().orEmpty().none { it.name.endsWith(".part") }, "nothing half is kept")
    }

    @Test
    fun `a redirect goes only where a picture may come from, and a host on this network is never asked`() {
        val asked = CopyOnWriteArrayList<URL>()
        fun desk(public: Boolean) = WebPictures(
            File(directory.toFile(), "web$public"),
            get = { url ->
                asked += url
                if (url.host == "example.com") WebFetch.Fetched("", null, moved = "http://192.0.2.1/x.png") else WebFetch.Fetched("image/png", "png".byteInputStream())
            },
            decode = { _, _ -> null },
            isPublic = { public },
        )
        runBlocking { desk(true).load("https://example.com/a", 40) }
        assertEquals(listOf("example.com"), asked.map { it.host }, "not followed to an address")
        asked.clear()
        runBlocking { desk(false).load("https://cdn.example.org/a", 40) }
        assertTrue(asked.isEmpty(), "a name that leads into this network")
    }

    @Test
    fun `markdown may load http too, but never from this phone or its network`() {
        val asked = CopyOnWriteArrayList<URL>()
        val private = setOf("printer.example.org")
        val fetch = WebFetch(
            get = { url ->
                asked += url
                if (url.path == "/moved") WebFetch.Fetched("", null, moved = "http://printer.example.org/x.png") else WebFetch.Fetched("image/png", "png".byteInputStream())
            },
            isPublic = { it !in private },
        )
        val into = File(directory.toFile(), "one.png")
        assertTrue(fetch.into("http://cdn.example.org/a.png", into, WebFetch.MOST_MARKDOWN, plain = true))
        assertFalse(fetch.into("http://cdn.example.org/a.png", into, WebFetch.MOST_MARKDOWN), "http only for markdown")
        for (url in listOf("http://192.0.2.1/a.png", "http://localhost/a.png", "http://printer.example.org/a.png", "https://cdn.example.org/moved")) {
            asked.clear()
            assertFalse(fetch.into(url, into, WebFetch.MOST_MARKDOWN, plain = true), url)
            assertTrue(asked.none { it.host == "printer.example.org" || it.host == "192.0.2.1" || it.host == "localhost" }, url)
        }
    }
}
