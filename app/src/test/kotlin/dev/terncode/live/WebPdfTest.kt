package dev.terncode.live

import java.io.File
import java.net.URL
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** A PDF linked in a message comes into the app only from out on the internet, and only a PDF. Nothing here reaches a network. */
class WebPdfTest {
    @TempDir
    lateinit var directory: Path

    private val asked = CopyOnWriteArrayList<URL>()

    private fun desk(public: Boolean, answer: (URL) -> WebFetch.Fetched?) = FileDesk(
        File(directory.toFile(), "files$public"), { error("no machine") },
        WebFetch(get = { url -> asked += url; answer(url) }, isPublic = { public }),
    )

    @Test
    fun `a PDF on this phone or its network is refused, also after a redirect`() {
        val pdf = { _: URL -> WebFetch.Fetched("application/pdf", "%PDF-1.7".byteInputStream()) }
        runBlocking {
            for (url in listOf("https://localhost/a.pdf", "http://127.0.0.1:9/a.pdf", "https://192.0.2.1/a.pdf", "https://[::1]/a.pdf", "https://printer.local/a.pdf", "file:///sdcard/a.pdf")) {
                assertNull(desk(true, pdf).webPdf(url), url)
            }
            assertNull(desk(false, pdf).webPdf("https://intranet.example.com/a.pdf"), "a name that leads into this network")
            assertTrue(asked.isEmpty(), "never asked: $asked")
            assertNull(desk(true) { url -> if (url.host == "example.com") WebFetch.Fetched("", null, moved = "http://192.0.2.1/a.pdf") else pdf(url) }.webPdf("https://example.com/a.pdf"))
            assertEquals(listOf("example.com"), asked.map { it.host }, "not followed to an address")
        }
    }

    @Test
    fun `only a real PDF is kept`() = runBlocking {
        val desk = desk(true) { url ->
            when (url.path) {
                "/page.pdf" -> WebFetch.Fetched("text/html", "<html>".byteInputStream())
                "/fake.pdf" -> WebFetch.Fetched("application/pdf", "<html>".byteInputStream())
                "/truncated.pdf" -> WebFetch.Fetched("application/pdf", "%PDF".byteInputStream())
                else -> WebFetch.Fetched("application/pdf", "%PDF-1.7".byteInputStream())
            }
        }
        assertNull(desk.webPdf("https://example.com/page.pdf"))
        assertNull(desk.webPdf("https://example.com/fake.pdf"))
        assertNull(desk.webPdf("https://example.com/truncated.pdf"))
        val kept = desk.webPdf("https://example.com/docs/Report.pdf#page=2")
        assertNotNull(kept)
        assertEquals("Report.pdf", kept!!.name)
        assertEquals("%PDF-1.7", kept.readText())
    }
}
