package dev.terncode.store

import dev.terncode.store.jvm.JvmStoreFiles
import dev.terncode.sync.outbox.OutboxCommand
import dev.terncode.sync.outbox.OutboxRow
import java.io.File
import java.nio.file.Path
import java.sql.DriverManager
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class UserStoreTest {
    @TempDir
    lateinit var directory: Path

    private val files by lazy { JvmStoreFiles(directory.toFile()) }

    private fun <T> store(work: (UserStore) -> T): T = UserStore(files.openUser()).use(work)

    private fun dev.terncode.sync.outbox.OutboxStore.put(row: OutboxRow) = writeAll(listOf(row))

    @Test
    fun `several rows are written together or not at all`() {
        store { s ->
            s.outbox("e").put(row("a"))
            s.outbox("f").put(row("stranger"))
            assertThrows(Exception::class.java) { s.outbox("e").writeAll(listOf(row("a", "later"), row("b"), row("stranger"))) }
            assertEquals(listOf(row("a")), s.outbox("e").readAll())
            s.outbox("e").writeAll(listOf(row("a", "later"), row("b")))
            assertEquals(listOf(row("a", "later"), row("b")), s.outbox("e").readAll())
        }
    }

    private fun row(id: String, state: String = "s", thread: String = "t") = OutboxRow(OutboxCommand(id, thread, "m-$id", "{\"payload of\":\"$id é🙂\"}"), state)

    @Test
    fun `rows come back as they were, in the order of their first write`() {
        store { s ->
            val rows = s.outbox("e")
            for (id in listOf("b", "a", "c")) rows.put(row(id))
            rows.put(row("b", "later"))
            rows.delete("a")
            rows.put(row("a", "again"))
        }
        store { s -> assertEquals(listOf(row("b", "later"), row("c"), row("a", "again")), s.outbox("e").readAll()) }
    }

    @Test
    fun `machines do not see each other's rows, nor change them`() = store { s ->
        s.outbox("e").put(row("a"))
        s.outbox("f").delete("a")
        assertEquals(emptyList<OutboxRow>(), s.outbox("f").readAll())
        assertThrows(Exception::class.java) { s.outbox("f").put(row("a", "stolen")) }
        assertEquals(listOf(row("a")), s.outbox("e").readAll())
        s.outbox("f").put(row("b"))
        s.outbox("f").put(row("b", "later"))
        assertEquals(listOf(row("b", "later")), s.outbox("f").readAll())
    }

    @Test
    fun `a commit is on the disk when it returns`() {
        files.openUser().use { driver ->
            assertEquals("2", driver.pragma("synchronous"), "FULL: the log is flushed at every commit")
            assertEquals("wal", driver.pragma("journal_mode"))
        }
        files.openCacheWriter().use { assertEquals("1", it.pragma("synchronous"), "NORMAL for what can be read again") }
    }

    @Test
    fun `what cannot be written is thrown`() {
        val rows = UserStore(files.openUser()).also { it.close() }.outbox("e")
        assertThrows(Exception::class.java) { rows.put(row("a")) }
    }

    @Test
    fun `a file of a newer app is refused and left alone`() {
        store { it.outbox("e").put(row("a")) }
        connect { it.createStatement().use { s -> s.execute("PRAGMA user_version = 99") } }
        assertThrows(IllegalStateException::class.java) { files.openUser() }
        connect { it.createStatement().use { s -> s.execute("PRAGMA user_version = 1") } }
        store { assertEquals(listOf(row("a")), it.outbox("e").readAll()) }
    }

    private fun connect(work: (java.sql.Connection) -> Unit) = DriverManager.getConnection("jdbc:sqlite:${files.user.path}").use(work)

    @Test
    fun `machines are kept, changed and removed with their secrets`() {
        val one = EnvironmentRecord("e", "Desk", "[]", 3, true, MachineRecord("{}", "1.2", "lan"), 10)
        store { s ->
            s.putEnvironment(one)
            s.putEnvironment(EnvironmentRecord("f", "Old", "[]", updatedAt = 5, isEnabled = false))
            SecretVault(s) { KEY }.put("token:e", "secret")
            s.outbox("e").put(row("a"))
        }
        store { s ->
            assertEquals(listOf("f", "e"), s.environments().map { it.id })
            assertEquals(one, s.environments().last())
            s.putEnvironment(one.copy(label = "Laptop"))
            s.removeEnvironment("f", listOf("token:f"))
            assertEquals(listOf("Laptop"), s.environments().map { it.label })
            s.removeEnvironment("e", listOf("token:e"))
            assertNull(s.secret("token:e"))
            assertEquals(1, s.outbox("e").readAll().size, "a message that was not delivered is not dropped silently")
        }
    }

    @Test
    fun `a token is in no file in the clear, and opens under its own name and key only`() {
        val token = "token-${"abcdefgh".repeat(8)}"
        store { s ->
            val vault = SecretVault(s) { KEY }
            vault.put("token:e", token)
            assertEquals(token, vault.get("token:e"))
            s.putSecret("token:f", checkNotNull(s.secret("token:e")))
            assertNull(vault.get("token:f"), "moved under another name")
            assertNull(SecretVault(s) { SecretKeySpec(ByteArray(32) { 9 }, "AES") }.get("token:e"), "another key")
            val sealed = checkNotNull(s.secret("token:e"))
            for (at in sealed.ciphertext.indices) {
                s.putSecret("bad", Sealed(sealed.iv, sealed.ciphertext.clone().also { it[at] = (it[at].toInt() xor 1).toByte() }))
                assertNull(vault.get("bad"))
            }
            vault.put("token:e", token)
            assertFalse(sealed.iv.contentEquals(checkNotNull(s.secret("token:e")).iv), "a new IV each time")
            for (file in directory.toFile().listFiles().orEmpty()) assertFalse(String(file.readBytes(), Charsets.ISO_8859_1).contains("abcdefgh"), file.name)
            vault.delete("token:e")
            assertNull(vault.get("token:e"))
        }
    }

    @Test
    fun `half of a first start leaves a file that opens`() {
        File(directory.toFile(), "user.db").writeBytes(ByteArray(0))
        store { assertTrue(it.environments().isEmpty()) }
    }

    private companion object {
        val KEY: SecretKey = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")
    }
}
