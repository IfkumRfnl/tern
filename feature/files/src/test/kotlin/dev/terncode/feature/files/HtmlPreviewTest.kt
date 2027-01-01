package dev.terncode.feature.files

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** An HTML preview loads from the workspace only the files beside its page that T3 would serve. */
class HtmlPreviewTest {
    private val page = "docs/site/index.html"
    private val base = HtmlPreview.baseOf(page)

    @Test
    fun `what lies below the page comes from the workspace, and nothing else of it`() {
        assertEquals("https://workspace.tern.invalid/docs/site/index.html", base)
        assertEquals("docs/site/style.css", HtmlPreview.served(page, java.net.URI(base).resolve("style.css?v=2").toString()))
        assertEquals("docs/site/img/a b.png", HtmlPreview.served(page, java.net.URI(base).resolve("img/a%20b.png").toString()))
        assertEquals("docs/site/app.mjs", HtmlPreview.served(page, java.net.URI(base).resolve("app.mjs").toString()))
        assertEquals("sandbox allow-scripts allow-forms allow-popups allow-downloads", HtmlPreview.rules(page)["Content-Security-Policy"])
        for (url in listOf(
            // No kind that a page is made of.
            "https://workspace.tern.invalid/docs/site/notes.txt", "https://workspace.tern.invalid/docs/site/keys.json",
            // Not below the page, hidden, or leading out.
            "https://workspace.tern.invalid/docs/secret.css", "https://workspace.tern.invalid/docs/site/.git/x.css",
            "https://workspace.tern.invalid/docs/site/../../x.css", "https://workspace.tern.invalid/docs/site/%2e%2e/x.css",
            // Any other address is not the workspace.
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
