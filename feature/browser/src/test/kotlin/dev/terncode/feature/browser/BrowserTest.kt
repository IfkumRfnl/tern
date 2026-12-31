package dev.terncode.feature.browser

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BrowserTest {
    @Test
    fun `a server that listens everywhere is reached as localhost`() {
        assertEquals("http://localhost:3000/a?b=0.0.0.0", Tunnel.localOf("http://0.0.0.0:3000/a?b=0.0.0.0"))
        assertEquals("http://localhost:5173/", Tunnel.localOf("http://[::]:5173/"))
        for (own in listOf("http://localhost:3000", "https://app.localhost/x", "http://[::1]:80/")) assertEquals(own, Tunnel.localOf(own))
        for (other in listOf("https://example.com/0.0.0.0", "ftp://localhost/", "src/x.kt", "http://10.0.0.2:3000")) assertEquals(null, Tunnel.localOf(other), other)
    }

    @Test
    fun `what is typed as an address`() {
        assertEquals("http://localhost:3000/", addressOf("3000"))
        assertEquals("http://localhost:3000/a", addressOf(":3000/a"))
        assertEquals("http://localhost:5173/x", addressOf(" localhost:5173/x "))
        assertEquals("https://example.com", addressOf("example.com"))
        assertEquals("http://example.com", addressOf("http://example.com"))
        assertEquals("https://duckduckgo.com/?q=std%3A%3Avector", addressOf("std::vector"))
        assertEquals("https://duckduckgo.com/?q=kotlin%20flow", addressOf("kotlin flow"))
        assertEquals("https://devbox:8080/x", addressOf("devbox:8080/x"))
    }

    @Test
    fun `what goes through the tunnel`() {
        for (h in listOf("localhost", "app.localhost", "127.0.0.1", "::1")) assertTrue(Tunnel.isLocal(h), h)
        for (h in listOf("localhost.example.com", "10.0.2.2", "")) assertFalse(Tunnel.isLocal(h), h)
    }

    @Test
    fun `a tab as it is sent`() {
        val t = Tab.of(Json.parseToJsonElement("""{"threadId":"t","tabId":"b","navStatus":{"_tag":"LoadFailed","url":"http://localhost:1/","title":"","code":-102,"description":"refused"},"canGoBack":true,"canGoForward":false,"runtime":"server","updatedAt":"x"}"""))
        assertEquals("http://localhost:1/", t.shown)
        assertTrue(t.streams && t.canGoBack)
        assertEquals("refused", t.about)
    }

    @Test
    fun `the float pops only for a reveal that comes after the first list`() {
        fun tab(id: String, reveal: String? = null, mark: Boolean = reveal != null) = FloatTab.of(
            Json.parseToJsonElement("""{"threadId":"t","tabId":"$id","navStatus":{"_tag":"Success","url":"http://localhost:1/","title":"x"},"canGoBack":false,"canGoForward":false,"runtime":"server","reveal":$mark${if (reveal == null) "" else ""","revealRequest":{"id":"$reveal","force":false}"""},"updatedAt":"x"}"""),
        )
        val r = Reveals()
        assertEquals(null, r.next(listOf(tab("a", "r1"))), "a reveal already in the first list")
        assertEquals(null, r.next(listOf(tab("a", "r1"), tab("b"))), "a new tab without a reveal")
        assertEquals("b", r.next(listOf(tab("a", "r1"), tab("b", "r2"))))
        assertEquals(null, r.next(listOf(tab("a", "r1"), tab("b", "r2"))), "the same request again, as after a navigation")
        assertEquals("a", r.next(listOf(tab("a", "r3"), tab("b", "r2"))))
        assertEquals("c", r.next(listOf(tab("a", "r3"), tab("b", "r2"), tab("c", mark = true))), "a new tab marked, from a server without requests")
    }
}
