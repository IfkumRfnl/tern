package dev.terncode.feature.render

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NearTest {
    @Test
    fun `a page reaches nothing near`() {
        for (h in listOf("localhost", "a.localhost", "printer.local", "192.168.1.1", "router", "[::1]", "pc.tail1.ts.net", "")) assertTrue(isNear(h), h)
        for (h in listOf("cdn.jsdelivr.net", "example.com")) assertFalse(isNear(h), h)
    }
}
