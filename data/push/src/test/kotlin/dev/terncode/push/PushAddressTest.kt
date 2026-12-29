package dev.terncode.push

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class PushAddressTest {
    private val rfc = Rfc8291
    private val address = PushAddress("https://push.example/upAbc123?up=1", rfc.target)

    @Test fun `line round trip`() {
        val line = address.toLine()
        val back = PushAddress.parse("  $line \n")!!
        assertEquals(address.endpoint, back.endpoint)
        assertArrayEquals(rfc.uaPublic, back.target.point)
        assertArrayEquals(rfc.auth, back.target.auth)
        assertEquals("push.example", back.host)
        assertFalse(line.any { it.isWhitespace() })
    }

    @Test fun `endpoints that are not plain https are refused`() {
        val bad = listOf(
            "http://push.example/x", "ftp://a/b", "https:///x", "https://user@push.example/x", "https://push.example/x#f",
            "file:///c:/x", "push.example/x", "", "https://push.example/a b", "https://push.example/" + "x".repeat(2000),
        )
        for (e in bad) {
            assertFalse(PushAddress.acceptable(e), e)
            assertNull(PushAddress.parse(PushAddress(e, rfc.target).toLine()), e)
        }
    }

    @Test fun `damaged lines are refused`() {
        val line = address.toLine()
        for (n in line.indices) assertNull(PushAddress.parse(line.take(n)), "cut at $n")
        for (i in line.indices) {
            val c = if (line[i] == 'A') "B" else "A"
            assertNull(PushAddress.parse(line.replaceRange(i, i + 1, c)), "changed at $i")
        }
    }

    @Test fun `nothing secret in toString or the fingerprint`() {
        val text = "$address ${address.fingerprint} ${address.target}"
        assertFalse(text.contains("upAbc123") || text.contains(b64(rfc.auth)))
        assertNotEquals(address.fingerprint, PushAddress("https://push.example/other", rfc.target).fingerprint)
    }
}
