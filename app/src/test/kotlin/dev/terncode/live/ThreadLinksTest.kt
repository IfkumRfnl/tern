package dev.terncode.live

import dev.terncode.feature.inbox.model.ThreadKey
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ThreadLinksTest {
    private val key = ThreadKey("env-1", "thread-2")

    @Test
    fun `a mention and a link lead back to the thread`() {
        assertEquals("[Fix  the pier](t3-thread://v2/env-1/thread-2)".replace("  ", " "), ThreadLinks.mention(key, "Fix [the] pier"))
        assertEquals("<t3-thread://v2/env-1/thread-2>", ThreadLinks.mention(key, " "))
        assertEquals("https://app.t3.codes/threads/env-1/thread-2", ThreadLinks.hosted(key))
        val odd = ThreadKey("a/b", "mcp:x 1.")
        assertEquals(odd, ThreadLinks.parse(ThreadLinks.hosted(odd), null))
        assertEquals(key, ThreadLinks.parse("t3-thread://v2/env-1/thread-2", null))
        assertEquals(key, ThreadLinks.parse("t3-thread://v1/thread-2", "env-1"))
        assertNull(ThreadLinks.parse("https://example.com/threads/a/b", "e"))
        assertNull(ThreadLinks.parse("https://app.t3.codes/threads/a", "e"))
    }
}
