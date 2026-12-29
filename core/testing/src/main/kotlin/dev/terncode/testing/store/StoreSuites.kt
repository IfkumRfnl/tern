package dev.terncode.testing.store

import dev.terncode.testing.outbox.OutboxStore
import dev.terncode.testing.outbox.OutgoingCommand
import dev.terncode.testing.outbox.RowKey
import dev.terncode.testing.outbox.RowUnreadable
import dev.terncode.testing.outbox.StoredCommand
import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** What the Keystore does to whoever wants its key. */
enum class KeyTrouble {
    None,

    /** `KeyPermanentlyInvalidatedException`, or the key is not there any more. */
    Invalidated,

    /** `UserNotAuthenticatedException`, `KeyStoreException` "device locked". */
    Locked,

    /** `ProviderException`, the Keystore service died or is busy. */
    Busy,

    /** An `IOException` or `KeyStoreException` while the key is loaded. */
    Unreachable;

    val isFinal get() = this == Invalidated
}

sealed interface VaultRead {
    data class Found(val secret: String) : VaultRead

    /** "Not paired": the user is asked to pair again. */
    data object Nothing : VaultRead

    /** It throws, or says that it cannot tell. */
    data object TryLater : VaultRead
}

interface VaultUnderTest {
    /** What happens to the next uses of the key, counted from 0 at each assignment. */
    var trouble: (use: Int) -> KeyTrouble

    fun put(name: String, secret: String)

    fun read(name: String): VaultRead

    /** Changes one bit of what is stored. */
    fun damage(name: String)

    /** The key is another one now, as after a restore. */
    fun changeKey()

    /** Whether the sealed secret is still in the file. */
    fun isStored(name: String): Boolean
}

fun interface VaultFactory {
    fun open(): VaultUnderTest
}

/** Decision 011.11: only a failed tag or an invalidated key means "not paired"; other Keystore errors are retried. For a subclass in data/store. */
abstract class VaultSuite(private val factory: VaultFactory) {
    private fun vault() = factory.open().also { it.put("token:e", "secret") }

    private val passing = KeyTrouble.entries.filter { it != KeyTrouble.None && !it.isFinal }

    @Test
    fun `a secret comes back`() = assertEquals(VaultRead.Found("secret"), vault().read("token:e"))

    @Test
    fun `there is none`() = assertEquals(VaultRead.Nothing, vault().read("token:f"))

    @Test
    fun `a failed tag is not paired`() {
        assertEquals(VaultRead.Nothing, vault().also { it.damage("token:e") }.read("token:e"), "changed")
        assertEquals(VaultRead.Nothing, vault().also { it.changeKey() }.read("token:e"), "another key")
    }

    @Test
    fun `an invalidated key is not paired`() = assertEquals(VaultRead.Nothing, vault().also { it.trouble = { KeyTrouble.Invalidated } }.read("token:e"))

    @Test
    fun `any other trouble is not, however long it lasts`() {
        for (trouble in passing) {
            val vault = vault()
            vault.trouble = { trouble }
            repeat(20) { assertEquals(VaultRead.TryLater, vault.read("token:e"), "$trouble") }
            assertTrue(vault.isStored("token:e"), "$trouble: it was deleted")
            vault.trouble = { KeyTrouble.None }
            assertEquals(VaultRead.Found("secret"), vault.read("token:e"), "$trouble, then it is well again")
        }
    }

    @Test
    fun `it is tried again`() {
        for (trouble in passing) {
            val vault = vault()
            var uses = 0
            vault.trouble = { use -> uses = use + 1; if (use == 0) trouble else KeyTrouble.None }
            val read = List(3) { vault.read("token:e") }
            assertEquals(VaultRead.Found("secret"), read.last(), "$trouble once: $read")
            assertTrue(read.none { it == VaultRead.Nothing }, "$trouble once: $read")
            assertTrue(uses >= 2, "$trouble: the key was asked for $uses times")
        }
    }

    @Test
    fun `trouble while there is nothing is still nothing certain, and a missing secret needs no key`() {
        val vault = vault()
        vault.trouble = { KeyTrouble.Busy }
        assertEquals(VaultRead.Nothing, vault.read("token:f"))
    }

    @Test
    fun `a secret that cannot be sealed leaves the one that is there`() {
        for (trouble in passing) {
            val vault = vault()
            vault.trouble = { trouble }
            assertTrue(runCatching { vault.put("token:e", "newer") }.isFailure, "$trouble: it says that it was kept")
            vault.trouble = { KeyTrouble.None }
            assertEquals(VaultRead.Found("secret"), vault.read("token:e"), "$trouble")
        }
    }
}

/** A user file that is open. */
interface UserFileUnderTest : AutoCloseable {
    /** `PRAGMA secure_delete`: 0, 1 or 2 (fast). */
    fun secureDelete(): Int

    fun putCommand(id: String, payload: String, state: String)

    fun setState(id: String, state: String)

    fun deleteCommand(id: String)

    /** What is stored as the ciphertext of a token. */
    fun putToken(name: String, sealed: ByteArray)

    fun deleteToken(name: String)
}

fun interface UserFileFactory {
    /** Opens the file in [directory], as a start of the app does. */
    fun open(directory: File): UserFileUnderTest
}

/** Decision 011.10: `PRAGMA secure_delete=ON` on the user database, which holds messages that were taken back and tokens. For a subclass in data/store. */
abstract class SecureDeleteSuite(private val factory: UserFileFactory) {
    private fun directory(test: (File) -> Unit) {
        val directory = kotlin.io.path.createTempDirectory("tern-user").toFile()
        try { test(directory) } finally { directory.deleteRecursively() }
    }

    private fun assertGone(directory: File, what: String, mark: String) {
        for (file in directory.walk().filter { it.isFile }) assertTrue(mark !in String(file.readBytes(), Charsets.ISO_8859_1), "$what is still in ${file.name}")
    }

    @Test
    fun `it is on, at every opening`() = directory { directory ->
        repeat(2) { n -> factory.open(directory).use { assertEquals(1, it.secureDelete(), "opening $n") } }
    }

    @Test
    fun `a message that was taken back is not in the file`() = directory { directory ->
        for (length in listOf(0, 200_000)) {
            val mark = "MARK-PAYLOAD-$length"
            factory.open(directory).use { it.putCommand("cmd-$length", mark + "p".repeat(length), "s"); it.putCommand("cmd-kept-$length", "KEPT", "s") }
            factory.open(directory).use { it.deleteCommand("cmd-$length") }
            assertGone(directory, "a payload of $length more characters", mark)
        }
    }

    @Test
    fun `nor is a state that was overwritten, or a token that was deleted or replaced`() = directory { directory ->
        factory.open(directory).use {
            it.putCommand("cmd-1", "payload", "MARK-STATE" + "s".repeat(3_000))
            it.putToken("token:e", "MARK-TOKEN-ONE".toByteArray())
            it.putToken("token:f", "MARK-TOKEN-TWO".toByteArray())
        }
        factory.open(directory).use {
            it.setState("cmd-1", "short")
            it.deleteToken("token:e")
            it.putToken("token:f", "x".toByteArray())
        }
        assertGone(directory, "a state", "MARK-STATE")
        assertGone(directory, "a deleted token", "MARK-TOKEN-ONE")
        assertGone(directory, "a replaced token", "MARK-TOKEN-TWO")
    }

    @Test
    fun `what is kept is kept`() = directory { directory ->
        factory.open(directory).use { it.putCommand("cmd-1", "MARK-KEPT", "s"); it.putCommand("cmd-2", "other", "s") }
        factory.open(directory).use { it.deleteCommand("cmd-2") }
        assertTrue(directory.walk().filter { it.isFile }.any { "MARK-KEPT" in String(it.readBytes(), Charsets.ISO_8859_1) })
    }
}

/** A real file with the rows of one machine's outbox. */
interface OutboxFileUnderTest : AutoCloseable {
    /** As the app would find it now. */
    fun open(): OutboxStore

    /** The row is made so that it cannot be read on this platform: too large for a cursor window, or of another type. */
    fun spoil(commandId: String)
}

fun interface OutboxFileFactory {
    fun create(): OutboxFileUnderTest
}

/** Decision 011.4 with a file: rows are read one by one. For a subclass in data/store, and one on Android. */
abstract class OutboxRowsSuite(private val factory: OutboxFileFactory) {
    private fun row(id: String, thread: String = "thread-a", size: Int = 10) = StoredCommand(OutgoingCommand(id, thread, "msg-$id", "p".repeat(size)), "state of $id")

    private val rows = listOf(row("cmd-1"), row("cmd-2", "thread-b"), row("cmd-3", size = 200_000), row("cmd-4"))

    private fun file(test: (OutboxFileUnderTest) -> Unit) = factory.create().use { file ->
        rows.forEach { file.open().write(it) }
        test(file)
    }

    private fun OutboxStore.readOrNull(id: String): StoredCommand? = try { read(id) } catch (_: RowUnreadable) { null }

    @Test
    fun `rows are read one by one, in order`() = file { file ->
        val store = file.open()
        assertEquals(rows.map { RowKey(it.command.commandId, it.command.threadId) }, store.keys())
        assertEquals(rows, rows.map { store.read(it.command.commandId) })
        assertNull(store.read("cmd-nobody"))
    }

    @Test
    fun `a row that cannot be read takes no other with it`() {
        for (bad in rows) file { file: OutboxFileUnderTest ->
            file.spoil(bad.command.commandId)
            val store = file.open()
            assertEquals(rows.map { RowKey(it.command.commandId, it.command.threadId) }, store.keys(), "the keys")
            val read = rows.map { store.readOrNull(it.command.commandId) }
            assertEquals(rows.map { if (it == bad) null else it }, read.mapIndexed { i, row -> if (rows[i] == bad) null else row })
        }
    }

    @Test
    fun `it can be deleted, and the others written`() = file { file ->
        file.spoil("cmd-2")
        val store = file.open()
        store.write(rows[0].copy(state = "later"))
        store.writeAll(listOf(row("cmd-5"), rows[3].copy(state = "later")))
        assertEquals("later", store.read("cmd-1")?.state)
        store.delete("cmd-2")
        assertEquals(listOf("cmd-1", "cmd-3", "cmd-4", "cmd-5"), file.open().keys().map { it.commandId })
        assertNull(file.open().read("cmd-2"))
    }

    @Test
    fun `it is there after another opening`() = file { file ->
        file.spoil("cmd-4")
        repeat(2) { assertEquals(4, file.open().keys().size) }
    }
}
