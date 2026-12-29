package dev.terncode.shell

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class RowMenuTest {
    @Test
    fun `move to project sends the target T3 reads, and none means an empty folder`() {
        assertEquals("""{"threadId":"t1","target":{"type":"project","projectId":"p2"}}""", moveWorkspace("t1", "p2").toString())
        assertEquals("""{"threadId":"t1","target":{"type":"scratch"}}""", moveWorkspace("t1", null).toString())
    }
}
