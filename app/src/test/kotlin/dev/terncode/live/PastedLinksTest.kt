package dev.terncode.live

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class PastedLinksTest {
    @Test
    fun `a whole pairing link, also wrapped in an app link, offers to pair`() {
        val link = "http://127.0.0.1:4783/pair#token=abc123"
        assertEquals(Pasted.Pairing(link), PastedLinks.of("  $link\n"))
        assertEquals(Pasted.Pairing(link), PastedLinks.of("tern://pair?pairingUrl=http%3A%2F%2F127.0.0.1%3A4783%2Fpair%23token%3Dabc123"))
    }

    @Test
    fun `text that is not exactly a pairing link never starts pairing`() {
        assertNull(PastedLinks.of("http://127.0.0.1:4783/pair"))
        assertNull(PastedLinks.of("pair with http://127.0.0.1:4783/pair#token=abc"))
        assertNull(PastedLinks.offer("fix the build"))
    }
}
