package dev.terncode.live

import java.io.File
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class IconFilesTest {
    @TempDir
    lateinit var directory: Path

    private val folder get() = File(directory.toFile(), "project-icons")
    private val files by lazy { IconFiles(folder) }

    private fun place(machine: String) = files.place(machine, "/w/app", null)

    private fun IconFiles.Place.put(words: String, isMark: Boolean = false): Boolean {
        home.mkdirs()
        val picture = scratch().also { it.writeText(words) }
        return files.keep(this, picture, isMark)
    }

    @Test
    fun `the icons of a machine go with it, and nothing else does`() {
        val beside = File(directory.toFile(), "0123456789abcdef").also { it.writeText("not an icon") }
        for (m in listOf("env", "env2")) {
            assertTrue(files.open(place(m)))
            assertTrue(place(m).put(m))
        }
        files.forget("env")
        assertFalse(place("env").home.exists())
        assertEquals("env2", place("env2").plain.readText())
        assertTrue(beside.exists())
    }

    @Test
    fun `an icon that comes after its machine was forgotten is not kept, also when that is paired again`() {
        val late = place("env")
        assertTrue(files.open(late))
        files.forget("env")
        val again = place("env")
        assertTrue(files.open(again))
        assertFalse(files.isCurrent(late))
        assertFalse(files.open(late))
        assertFalse(late.put("old"))
        assertEquals(emptyList<String>(), again.home.list().orEmpty().toList())
        assertTrue(again.put("new"))
        assertEquals("new", again.plain.readText())
    }

    @Test
    fun `what was kept before there were folders is taken over, or goes`() {
        folder.mkdirs()
        val name = place("env").name
        File(folder, "$name.mark").writeText("mine")
        File(folder, "fedcba9876543210").writeText("somebody's")
        val other = File(folder, "notes.txt").also { it.writeText("no icon") }
        assertTrue(files.open(place("env")))
        assertEquals("mine", place("env").marked.readText())
        files.forget("env2")
        assertEquals(setOf(place("env").home.name, other.name), folder.list().orEmpty().toSet())
        assertEquals("mine", place("env").marked.readText())
    }

    @Test
    fun `an icon that is no mark any more replaces the mark`() {
        assertTrue(files.open(place("env")))
        place("env").put("mark", isMark = true)
        place("env").put("plain")
        assertEquals(listOf(place("env").name), place("env").home.list().orEmpty().toList())
    }
}
