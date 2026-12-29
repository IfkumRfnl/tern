package dev.terncode.live

import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** Pinned machines (T3 #49354) and those taken off (T3 #49797), on this phone. */
class MachineMarksTest {
    @TempDir
    lateinit var directory: Path

    private fun marks() = MachineMarks(WholeFile(directory.resolve("marks").toFile())).apply { load() }

    @Test
    fun `pinned machines come first, each part in its order, and the pins outlast a restart`() {
        val names = listOf("alpha", "beta", "gamma", "delta")
        assertSame(names, MachineMarks.pinnedFirst(names) { false }, "nothing pinned: the same list")
        assertSame(names, MachineMarks.pinnedFirst(names) { it == "alpha" }, "already first: the same list")
        assertEquals(listOf("beta", "delta", "alpha", "gamma"), MachineMarks.pinnedFirst(names) { it == "delta" || it == "beta" })
        val one = marks()
        var told: Set<String>? = null
        one.pinsChanged = { told = it }
        one.pin("delta", true)
        assertEquals(setOf("delta"), told)
        assertEquals(setOf("delta"), marks().pins.value)
        // Taken off, it loses its pin as well.
        one.remove("delta")
        assertEquals(emptySet<String>(), marks().pins.value)
        assertEquals(setOf("delta"), marks().removed())
    }
}
