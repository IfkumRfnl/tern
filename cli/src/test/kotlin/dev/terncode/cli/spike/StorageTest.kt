package dev.terncode.cli.spike

import dev.terncode.cli.Args
import dev.terncode.cli.Context
import dev.terncode.connect.ConnectFailure
import dev.terncode.connect.Secret
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.AclFileAttributeView
import java.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir

class StorageTest {
    @TempDir lateinit var dir: Path

    private object NoDpapi : KeyProtector {
        override val name = "dpapi"
        override fun protect(key: ByteArray) = null
        override fun unprotect(data: ByteArray) = null
    }

    private fun Vault(dir: Path, name: String, protector: KeyProtector) = Vault(dir, name, protector) { asked++ }

    private var asked = 0

    @Test
    @EnabledOnOs(OS.WINDOWS)
    fun `DPAPI is reachable and the vault opens again with it`() {
        val vault = Vault(dir, "s3", Dpapi)
        vault["device token"] = Secret("value-one-Ünïcode")
        assertEquals("dpapi", vault.protection)
        val again = Vault(dir, "s3", Dpapi)
        assertEquals(Secret("value-one-Ünïcode"), again["device token"])
        assertNull(again["other"])
        val key = Files.readAllBytes(dir.resolve("s3.key"))
        assertTrue(key.size > 100 && key[0] == 1.toByte())
        assertNull(Dpapi.unprotect(ByteArray(64)))
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    fun `the files are for this user only`() {
        Vault(dir.resolve("a"), "s3", NoDpapi)["x"] = Secret("value")
        for (file in listOf("a", "a/s3.key", "a/s3.bin")) {
            val acl = Files.getFileAttributeView(dir.resolve(file), AclFileAttributeView::class.java).acl
            assertEquals(1, acl.size, file)
            assertTrue(acl.single().principal().name.endsWith(System.getProperty("user.name"), ignoreCase = true), file)
        }
    }

    @Test
    fun `without DPAPI it says so and still works`() {
        val vault = Vault(dir, "s3", NoDpapi)
        vault["x"] = Secret("value-two")
        assertEquals("user_acl", vault.protection)
        assertEquals(1, asked)
        assertEquals(Secret("value-two"), Vault(dir, "s3", NoDpapi)["x"])
    }

    @Test
    fun `nothing is readable in the file, and a changed or foreign file is refused`() {
        val vault = Vault(dir, "s3", TestProtector)
        vault["device token"] = Secret("plain-text-marker")
        val file = dir.resolve("s3.bin")
        val bytes = Files.readAllBytes(file)
        assertFalse("marker" in String(bytes, Charsets.ISO_8859_1))
        bytes[bytes.size - 1] = (bytes.last() + 1).toByte()
        Files.write(file, bytes)
        assertThrows(VaultUnreadable::class.java) { Vault(dir, "s3", TestProtector)["device token"] }
        Files.move(file, dir.resolve("s2.bin"))
        Files.copy(dir.resolve("s3.key"), dir.resolve("s2.key"))
        assertThrows(VaultUnreadable::class.java) { Vault(dir, "s2", TestProtector)["device token"] }
    }

    @Test
    fun `the result file takes names and numbers, and refuses a known secret`() {
        val ledger = SecretLedger().apply { add(Secret("abcd1234secret")) }
        val hasher = Hasher(Hasher.newSalt())
        val file = ResultFile(dir, "S3", "r1", ledger)
        val entry = Entry("x", hasher)
        entry.name("a", "https://private.example.invalid/?t=1")
        entry.names("b", listOf("ok_name", "Not Ok"))
        entry.scopes(listOf("orchestration:read", "eyJhbGciOiJFUzI1NiJ9.x.y"))
        entry.claims(listOf("aud", "some claim"))
        entry.serverVersion("1.2.3 (PC of someone)")
        entry.hash("email", "someone@example.invalid")
        entry.failure(ConnectFailure.of("step", 401, """{"code":"a b c","traceId":"00112233445566778899aabbccddeeff"}"""))
        file.append(entry.json(Outcome.FAILED, Instant.EPOCH))
        val text = Files.readString(file.file)
        for (private in listOf("private.example", "Not Ok", "eyJ", "some claim", "someone", "PC of", "a b c", "00112233")) assertFalse(private in text, private)
        assertTrue("ok_name" in text && "orchestration:read" in text && "\"aud\"" in text)
        val before = Files.readString(file.file)
        assertThrows(IllegalStateException::class.java) { file.append(JsonObject(mapOf("x" to kotlinx.serialization.json.JsonPrimitive("has abcd1234secret in it")))) }
        assertEquals(before, Files.readString(file.file))
    }

    @Test
    fun `hashes compare within a run and not across runs`() {
        val one = Hasher(Hasher.newSalt())
        assertEquals(one.of("a@example.invalid"), one.of("a@example.invalid"))
        assertNotEquals(one.of("a@example.invalid"), Hasher(Hasher.newSalt()).of("a@example.invalid"))
        assertEquals(12, one.of("x").length)
    }

    @Test
    fun `the screen hides a secret that slipped into a message`() {
        val inner = ScriptedTerminal().on("x", "typed-secret")
        val ledger = SecretLedger()
        val terminal = ScrubbingTerminal(inner, ledger)
        terminal.secret("x")
        terminal.show("message with typed-secret inside")
        assertEquals("message with [removed] inside", inner.screen.lines()[1])
    }

    @Test
    fun `without a console the commands do nothing`() {
        // A Gradle worker has no console, exactly like an agent's shell.
        assertNull(ConsoleTerminal.attached())
        val context = Context(Path.of(System.getProperty("tern.root")), "http://127.0.0.1:4783")
        for (name in listOf("s2", "s3")) assertEquals(77, runBlocking { SpikeCommand(name).run(context, Args(listOf("methods"))) })
    }

    @Test
    fun `a machine label cannot steer the terminal`() {
        assertEquals("[2Jabc", ScreenText.label("\u001b[2Jab\u202ec\r\n\u0007\u2028"))
        assertEquals(60, ScreenText.label("x".repeat(500)).length)
    }
}
