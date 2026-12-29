package dev.terncode.cli

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.api.condition.EnabledIfSystemProperty

/**
 * `scripts/tern.ps1` in a throwaway repository, with a build that only writes down that it ran. There is no java in
 * it: what counts is which copy it starts, and that is said before it starts. Second review, 1.
 */
// The slow tier (tasks/README.md): runs only with `-Pslow`.
@EnabledIfSystemProperty(named = "tern.slow", matches = "true")
@EnabledOnOs(OS.WINDOWS)
class LauncherTest {
    @TempDir lateinit var dir: Path
    private val root get() = dir.resolve("project")
    private val copies get() = root.resolve("tools/toolchain/tern")
    private val spike get() = dir.resolve("local/TernCode/spike")
    private val sources = listOf("cli/src/main/kotlin/A.kt", "data/connect/build.gradle.kts", "core/protocol/src/main/kotlin/B.kt")

    private class Ran(val code: Int, val text: String)

    @BeforeEach
    fun project() {
        Files.createDirectories(dir.resolve("local"))
        write("scripts/tern.ps1", Files.readString(Path.of(System.getProperty("tern.root"), "scripts/tern.ps1")))
        write("scripts/g.ps1", BUILD)
        write(".gitignore", "build/\ntools/toolchain/\nbuilds.txt\n")
        sources.forEach { write(it, "one") }
        git("init", "-q")
        commit()
    }

    private fun write(path: String, text: String) {
        val file = root.resolve(path)
        Files.createDirectories(file.parent)
        Files.writeString(file, text)
    }

    private fun process(vararg command: String): Ran {
        val builder = ProcessBuilder(*command).directory(root.toFile()).redirectErrorStream(true)
        builder.environment()["LOCALAPPDATA"] = dir.resolve("local").toString()
        builder.environment().keys.removeIf { it.startsWith("GIT_") || it.startsWith("T3CODE_") || it.startsWith("CLAUDE") }
        val process = builder.start().also { it.outputStream.close() }
        val text = process.inputStream.readBytes().decodeToString()
        assertTrue(process.waitFor(60, TimeUnit.SECONDS))
        return Ran(process.exitValue(), text)
    }

    private fun git(vararg words: String) = process("git", "-c", "user.name=test", "-c", "user.email=test@example.invalid", "-c", "core.autocrlf=false", "-c", "commit.gpgsign=false", *words).also { assertEquals(0, it.code, it.text) }

    private fun commit(): String {
        git("add", "-A")
        git("commit", "-q", "--allow-empty", "-m", "x")
        return git("rev-parse", "HEAD").text.trim()
    }

    private fun tern(vararg words: String) = process("pwsh", "-NoProfile", "-File", root.resolve("scripts/tern.ps1").toString(), *words)

    private fun builds() = root.resolve("builds.txt").let { if (Files.exists(it)) Files.readAllLines(it).size else 0 }

    private fun copied() = if (Files.exists(copies)) Files.list(copies).use { s -> s.map { it.fileName.toString() }.filter { it != "current.txt" }.toList() } else emptyList()

    private fun started(ran: Ran) = Regex("Tern copy of commit ([0-9a-f]{12})").find(ran.text)?.groupValues?.get(1)

    private fun store(name: String) {
        Files.createDirectories(spike)
        Files.writeString(spike.resolve(name), "x")
    }

    @Test
    fun `the first run makes a copy of the commit, outside the build folders, and later runs use it`() {
        val commit = commit()
        assertEquals(commit.take(12), started(tern("s2")))
        assertEquals(listOf(commit), copied())
        assertEquals(commit, Files.readString(copies.resolve("$commit/commit.txt")).trim())
        // A later build, by anyone, and a later commit change nothing for it.
        val jar = Files.readString(copies.resolve("$commit/lib/cli.jar"))
        write("cli/build/install/tern/lib/cli.jar", "rebuilt by someone")
        sources.forEach { write(it, "two") }
        commit()
        for (word in listOf("s2", "s3", "status")) assertEquals(commit.take(12), started(tern(word)), word)
        assertEquals(jar, Files.readString(copies.resolve("$commit/lib/cli.jar")))
        assertEquals(1, builds())
    }

    @Test
    fun `sources that differ from the commit are not frozen, and the copy there is runs`() {
        for (source in sources + "core/protocol/src/main/kotlin/New.kt") {
            write(source, "changed")
            val refused = tern("s2")
            assertTrue(refused.code == 1 && "committed sources only" in refused.text && source in refused.text) { refused.text }
            assertEquals(emptyList<String>(), copied())
            if (source in sources) git("checkout", "-q", "--", source) else Files.delete(root.resolve(source))
        }
        assertEquals(0, builds())
        val commit = commit()
        assertEquals(0, tern("build").code)
        write(sources[2], "changed")
        val build = tern("build")
        assertTrue(build.code == 1 && "stays in use" in build.text) { build.text }
        for (word in listOf("s2", "s3", "status")) assertEquals(commit.take(12), started(tern(word)), word)
        assertEquals(1, builds())
    }

    @Test
    fun `sources that change while they are built are not frozen`() {
        write("scripts/g.ps1", "$BUILD\nSet-Content \"\$PSScriptRoot\\..\\core\\protocol\\src\\main\\kotlin\\B.kt\" meanwhile")
        commit()
        val ran = tern("build")
        assertTrue(ran.code == 1 && "committed sources only" in ran.text) { ran.text }
        assertEquals(emptyList<String>(), copied())
    }

    @Test
    fun `nothing is rebuilt while a spike has stored something`() {
        val first = commit()
        assertEquals(0, tern("build").code)
        write(sources[0], "two")
        val second = commit()
        for (name in listOf("s2.state.json", "s2.bin", "s3.key", "s3.lock")) {
            store(name)
            val ran = tern("build")
            assertTrue(ran.code == 1 && "under way" in ran.text && name in ran.text) { ran.text }
            assertEquals(first.take(12), started(tern("s2")))
            Files.delete(spike.resolve(name))
        }
        assertEquals(1, builds())
        assertEquals(0, tern("build").code)
        assertEquals(second.take(12), started(tern("s3")))
        assertEquals(setOf(first, second), copied().toSet())
    }

    @Test
    fun `with no copy at all one is made, or what is stored could not be ended`() {
        val commit = commit()
        store("s3.state.json")
        assertEquals(commit.take(12), started(tern("s3")))
    }

    @Test
    fun `a build that fails leaves the copy there is in use`() {
        val commit = commit()
        assertEquals(0, tern("build").code)
        write("scripts/g.ps1", "exit 1")
        write(sources[0], "two")
        commit()
        val ran = tern("build")
        assertTrue(ran.code == 1 && "the build failed" in ran.text && "stays in use" in ran.text) { ran.text }
        assertEquals(listOf(commit), copied())
        assertEquals(commit.take(12), started(tern("s2")))
    }

    @Test
    fun `status and other commands never build`() {
        for (word in listOf("status", "list", "build2")) {
            val ran = tern(word)
            assertTrue(ran.code == 1 && "no copy" in ran.text) { ran.text }
        }
        assertEquals(1, tern("build", "now").code)
        assertEquals(0, builds())
        assertFalse(Files.exists(spike))
    }

    private companion object {
        /** Stands in for scripts/g.ps1. */
        val BUILD = """
            if (${'$'}args[0] -eq '--stop') { exit 0 }
            ${'$'}root = Split-Path ${'$'}PSScriptRoot
            New-Item -ItemType Directory -Force "${'$'}root\cli\build\install\tern\lib" | Out-Null
            Set-Content "${'$'}root\cli\build\install\tern\lib\cli.jar" (Get-Content -Raw "${'$'}root\cli\src\main\kotlin\A.kt")
            Add-Content "${'$'}root\builds.txt" "${'$'}args"
        """.trimIndent()
    }
}
