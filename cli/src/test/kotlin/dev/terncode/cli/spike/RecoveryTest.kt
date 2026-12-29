package dev.terncode.cli.spike

import dev.terncode.connect.Secret
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir

/** Files that are damaged, locked, gone or shared. F1, F2, F5 and the crash file. */
class RecoveryTest {
    @TempDir lateinit var dir: Path
    private lateinit var rig: Rig

    @BeforeEach
    fun start() { rig = Rig(dir) }

    @AfterEach
    fun stop() = rig.close()

    private fun link() = "${rig.machine.origin}/pair#token=${rig.machine.pairingCode()}"

    private fun s2() = ScriptedTerminal().on("enter. go on", "").on("Type yes", "yes").on("^Pairing link", link())

    private fun s3() = ScriptedTerminal().on("enter. go on", "").on("Type yes", "yes").on("Type agree", "agree")
        .on("Email of your", rig.clerk.email).on("Which one", "2").on("Password", rig.clerk.password)

    private fun snapshot(prefix: String) = rig.stored().filter { it.fileName.toString().startsWith(prefix) }.associate { it.fileName.toString() to Files.readAllBytes(it).toList() }

    @Test
    fun `a write that breaks off leaves the old content`() {
        val file = dir.resolve("a.json")
        Files.writeString(file, "old")
        // The temporary file cannot be made, which is what a full disk or a virus scanner looks like.
        val temp = Files.createDirectories(dir.resolve("a.tmp/inside"))
        assertTrue(runCatching { SpikeFiles.replace(file, temp.parent, "new and longer".toByteArray()) }.isFailure)
        assertEquals("old", Files.readString(file))
        SpikeFiles.replace(file, dir.resolve("b.tmp"), "new".toByteArray())
        assertEquals("new", Files.readString(file))
        assertFalse(Files.exists(dir.resolve("b.tmp")))
    }

    @Test
    fun `state, vault and result are all replaced, never written in place`() {
        assertEquals(0, rig.run("s2", s2(), "pair"))
        val result = Files.walk(rig.evidence).use { s -> s.filter(Files::isRegularFile).toList() }.single()
        val before = listOf("s2.state.json", "s2.bin").map(rig.home::resolve).plus(listOf(result)).associateWith { Files.readString(it, Charsets.ISO_8859_1) }
        // With the temporary names taken, a write in place would still go through; a replacement cannot.
        val blockers = listOf(rig.home.resolve("s2.state.tmp"), rig.home.resolve("s2.tmp"), result.resolveSibling(result.fileName.toString().replace(".json", ".tmp")))
        blockers.forEach { Files.createDirectories(it.resolve("x")) }
        rig.run("s2", s2().on("enter. go on", "", "q"), "pair")
        before.forEach { (file, text) -> assertEquals(text, Files.readString(file, Charsets.ISO_8859_1), file.fileName.toString()) }
    }

    @Test
    fun `every way a stored file can be bad is the same failure, and nothing is replaced`() {
        fun vault() = Vault(dir, "s3", TestProtector) { error("not expected") }
        val damages = mapOf<String, (Path, Path) -> Unit>(
            "short data" to { data, _ -> Files.write(data, ByteArray(5)) },
            "empty data" to { data, _ -> Files.write(data, ByteArray(0)) },
            "no key" to { _, key -> Files.delete(key) },
            "empty key" to { _, key -> Files.write(key, ByteArray(0)) },
            "short key" to { _, key -> Files.write(key, byteArrayOf(0, 1, 2)) },
            "unknown key form" to { _, key -> Files.write(key, byteArrayOf(9) + ByteArray(32)) },
            "a folder instead of the key" to { _, key -> Files.delete(key); Files.createDirectory(key) },
        )
        for ((name, damage) in damages) {
            dir.toFile().listFiles()!!.filter { it.name.startsWith("s3") }.forEach { it.deleteRecursively() }
            vault()["x"] = Secret("value")
            damage(dir.resolve("s3.bin"), dir.resolve("s3.key"))
            assertThrows(VaultUnreadable::class.java, { vault()["x"] }, name)
            assertThrows(VaultUnreadable::class.java, { vault()["y"] = Secret("other") }, name)
            if (name == "no key") assertFalse(Files.exists(dir.resolve("s3.key")))
        }
    }

    @Test
    fun `a damaged progress file leads to the same recovery, and only this spike's files go`() {
        for ((spike, other, named) in listOf(Triple("s2", "s3", "Sharing & access"), Triple("s3", "s2", "account page, devices"))) {
            assertEquals(0, rig.run("s2", s2(), "pair"))
            assertEquals(0, rig.run("s3", s3(), "login"))
            val kept = snapshot(other)
            for (bad in listOf("", "{", "[]", """{"run":"1"}""", """{"run":"../../x","sent":0,"outcomes":{},"due":{},"hold":{},"agreed":[],"left":[]}""")) {
                Files.writeString(rig.home.resolve("$spike.state.json"), bad)
                val user = ScriptedTerminal().on("Type delete", "no", "")
                assertEquals(1, rig.run(spike, user))
                assertTrue(named in user.screen) { user.screen.toString() }
                assertFalse("Delete ${rig.home}" in user.screen)
                assertTrue(Files.exists(rig.home.resolve("$spike.bin")))
            }
            assertEquals(0, rig.run(spike, ScriptedTerminal().on("Type delete", "delete")))
            assertEquals(emptyMap<String, List<Byte>>(), snapshot(spike))
            assertEquals(kept, snapshot(other))
            rig.home.toFile().listFiles()!!.forEach { it.delete() }
        }
    }

    @Test
    fun `an unreadable vault is kept until the user says delete`() {
        assertEquals(0, rig.run("s3", s3(), "login"))
        Files.write(rig.home.resolve("s3.key"), byteArrayOf(1) + ByteArray(32))
        assertEquals(1, rig.run("s3", s3().on("Type delete", "q"), "logout"))
        assertTrue(Files.exists(rig.home.resolve("s3.bin")))
        val user = s3().on("Type delete", "delete")
        assertEquals(0, rig.run("s3", user, "logout"))
        assertTrue("T3 Connect" in user.screen && "account page" in user.screen)
        assertEquals(emptyList<Path>(), rig.stored())
    }

    @Test
    fun `cleaning up works although the result file cannot be written`() {
        assertEquals(0, rig.run("s2", s2(), "pair"))
        assertEquals(0, rig.run("s3", s3(), "login"))
        rig.evidence.toFile().deleteRecursively()
        Files.writeString(rig.evidence, "a file where the folder should be")
        val user = s2()
        assertEquals(0, rig.run("s2", user, "clean"))
        assertTrue("could not be written" in user.screen && "revocation_confirmed" in user.screen)
        assertEquals(0, rig.run("s3", s3(), "logout"))
        assertFalse(rig.clerk.sessionAlive)
        assertEquals(emptyList<Path>(), rig.stored())
    }

    @Test
    fun `a step whose result cannot be written is not passed, and what it made is kept`() {
        Files.writeString(rig.evidence, "a file where the folder should be")
        assertEquals(75, rig.run("s2", s2().on("enter. go on", "", "q"), "pair"))
        assertTrue("\"pair\":\"FAILED\"" in Files.readString(rig.home.resolve("s2.state.json")))
        assertTrue("HELD" in rig.vault("s2")["pairing.1"]!!.reveal())
    }

    @Test
    fun `one window per spike, and the other spike is free`() {
        assertEquals(0, rig.run("s2", s2(), "pair"))
        var seen = 0
        rig.onSleep = {
            if (seen == 0) {
                seen = 1
                val second = s2()
                val before = rig.requests()
                assertEquals(1, rig.run("s2", second, "clean"))
                assertTrue("Another window" in second.screen)
                assertEquals(1, rig.run("s2", s2(), "revoke"))
                assertEquals(before, rig.requests())
                assertEquals(0, rig.run("s2", s2(), "status"))
                assertEquals(0, rig.run("s3", s3(), "methods"))
            }
        }
        assertEquals(0, rig.run("s2", s2(), "recheck"))
        assertEquals(1, seen)
        assertEquals(0, rig.run("s2", s2(), "clean"))
        assertFalse(Files.exists(rig.home.resolve("s2.lock")))
    }

    @Test
    fun `after a wait the files on disk count`() {
        assertEquals(0, rig.run("s2", s2(), "pair"))
        val state = rig.home.resolve("s2.state.json")
        var moved = false
        rig.onSleep = {
            if (!moved && rig.waited > 65 * 60_000) {
                moved = true
                val due = Regex("\"recheck pair\":(\\d+)").find(Files.readString(state))!!.groupValues[1].toLong()
                Files.writeString(state, Files.readString(state).replace("$due", "${due + 15 * 60_000}"))
            }
        }
        assertEquals(0, rig.run("s2", s2(), "recheck"))
        assertTrue(rig.waited in 84 * 60_000L..86 * 60_000L) { "${rig.waited}" }
    }

    @Test
    fun `files removed during a wait end the run without a request or a new file`() {
        assertEquals(0, rig.run("s2", s2(), "pair"))
        val before = rig.requests()
        rig.onSleep = { rig.stored().forEach(Files::delete) }
        val user = s2()
        assertEquals(75, rig.run("s2", user, "recheck"))
        assertTrue("removed meanwhile" in user.screen)
        assertEquals(before, rig.requests())
        assertEquals(emptyList<Path>(), rig.stored())
    }

    private object NoDpapi : KeyProtector {
        override val name = "dpapi"
        override fun protect(key: ByteArray) = null
        override fun unprotect(data: ByteArray) = null
    }

    @Test
    fun `without DPAPI the user is told and asked before anything is stored or sent`() {
        rig.protector = NoDpapi
        for (no in listOf("q", "n", "")) {
            val user = s2().on("Type yes", "yes").on("go on that way", no, "q")
            assertEquals(75, rig.run("s2", user, "pair"))
            assertTrue("data protection (DPAPI) did not answer" in user.screen)
            assertEquals(0, rig.requests())
            assertFalse(Files.exists(rig.home.resolve("s2.key")) || Files.exists(rig.home.resolve("s2.bin")))
        }
        assertEquals(0, rig.run("s2", s2(), "pair"))
        assertEquals("user_acl", rig.last("pair").text("storage"))
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    fun `a child that keeps talking and never ends is given up`() {
        val started = System.nanoTime()
        val stuck = DpapiProcess({ listOf("${System.getenv("SystemRoot")}\\System32\\ping.exe", "-n", "40", "127.0.0.1") }, timeoutMs = 1_000)
        assertNull(stuck.protect(ByteArray(32)))
        assertTrue((System.nanoTime() - started) / 1_000_000 < 8_000)
    }

    @Test
    fun `a crash file is removed with the rest`() {
        assertEquals(0, rig.run("s3", s3(), "login"))
        for (name in listOf("s2.crash.log", "s3.crash.log", "s3.crash-replay.log")) Files.writeString(rig.home.resolve(name), "memory")
        assertEquals(0, rig.run("s3", s3(), "logout"))
        assertEquals(listOf("s2.crash.log"), rig.stored().map { it.fileName.toString() }) // the other window's
    }
}
