package dev.terncode.feature.files

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** An HTML preview loads only the workspace files beside its page that T3 would serve, never a script, never another address. */
class HtmlPreviewTest {
    private val page = "docs/site/index.html"
    private val base = HtmlPreview.baseOf(page)

    @Test
    fun `styles, pictures and fonts below the page come from the workspace, and nothing else is fetched`() {
        assertEquals("https://workspace.tern.invalid/docs/site/index.html", base)
        assertEquals("docs/site/style.css", HtmlPreview.served(page, java.net.URI(base).resolve("style.css?v=2").toString()))
        assertEquals("docs/site/img/a b.png", HtmlPreview.served(page, java.net.URI(base).resolve("img/a%20b.png").toString()))
        for (url in listOf(
            // Scripts never load, so none can run.
            "https://workspace.tern.invalid/docs/site/app.js", "https://workspace.tern.invalid/docs/site/app.mjs",
            // Not below the page, hidden, or leading out.
            "https://workspace.tern.invalid/docs/secret.css", "https://workspace.tern.invalid/docs/site/.git/x.css",
            "https://workspace.tern.invalid/docs/site/../../x.css", "https://workspace.tern.invalid/docs/site/%2e%2e/x.css",
            // Any other address: the web, this phone, its network, its files.
            "https://example.com/docs/site/style.css", "http://workspace.tern.invalid/docs/site/style.css",
            "https://workspace.tern.invalid:8443/docs/site/style.css", "https://me@workspace.tern.invalid/docs/site/style.css",
            "http://127.0.0.1:9/docs/site/a.png", "https://192.0.2.1/docs/site/a.png", "file:///sdcard/docs/site/a.png",
            "content://dev.terncode.android.files/a/a.png", "javascript:alert(1)",
        )) assertNull(HtmlPreview.served(page, url), url)
    }

    @Test
    fun `a tapped link is a workspace file or a web address, nothing else`() {
        assertEquals(HtmlPreview.Link.File("docs/other.html", "intro"), HtmlPreview.linkOf(java.net.URI(base).resolve("../other.html#intro").toString()))
        assertEquals(HtmlPreview.Link.Web("https://example.com/a.pdf"), HtmlPreview.linkOf("https://example.com/a.pdf"))
        assertNull(HtmlPreview.linkOf("javascript:alert(1)"))
        assertNull(HtmlPreview.linkOf("file:///sdcard/a.html"))
        assertNull(HtmlPreview.linkOf("intent://x#Intent;end"))
    }
}
