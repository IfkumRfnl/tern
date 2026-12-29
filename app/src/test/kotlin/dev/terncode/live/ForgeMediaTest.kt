package dev.terncode.live

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ForgeMediaTest {
    private val secret = "0123456789abcdef0123456789abcdef"

    @Test
    fun `only uploads of a GitLab project go through the machine`() {
        assertEquals("https://git.example.org/a/b/uploads/$secret/x%20y.png", ForgeMedia.fetchUrl("https://git.example.org/a/b/uploads/$secret/x%20y.png?w=1"))
        assertEquals("https://gitlab.com/-/project/7/uploads/$secret/x.png", ForgeMedia.fetchUrl("https://gitlab.com/-/project/7/uploads/$secret/x.png"))
        assertNull(ForgeMedia.fetchUrl("https://gitlab.com/a/-/b/uploads/$secret/x.png"))
        assertNull(ForgeMedia.fetchUrl("https://me:pw@gitlab.com/a/b/uploads/$secret/x.png"))
        assertNull(ForgeMedia.fetchUrl("https://gitlab.com/a/b/uploads/short/x.png"))
    }
}
