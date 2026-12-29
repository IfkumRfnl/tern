package dev.terncode.store

import dev.terncode.store.jvm.JvmStoreFiles
import dev.terncode.sync.outbox.OutboxCommand
import dev.terncode.sync.outbox.OutboxRow
import dev.terncode.testing.outbox.OutboxStore
import dev.terncode.testing.outbox.OutgoingCommand
import dev.terncode.testing.outbox.RowKey
import dev.terncode.testing.outbox.RowUnreadable
import dev.terncode.testing.outbox.StoredCommand
import dev.terncode.testing.store.KeyTrouble
import dev.terncode.testing.store.OutboxFileUnderTest
import dev.terncode.testing.store.OutboxRowsSuite
import dev.terncode.testing.store.SecureDeleteSuite
import dev.terncode.testing.store.UserFileUnderTest
import dev.terncode.testing.store.VaultRead
import dev.terncode.testing.store.VaultSuite
import dev.terncode.testing.store.VaultUnderTest
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.InvalidKeyException
import java.security.KeyStoreException
import java.security.ProviderException
import java.sql.DriverManager
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

// The suites of :core:testing for the user file and the vault, on real files.

private fun directory(): File = Files.createTempDirectory("tern-store").toFile().also { d -> Runtime.getRuntime().addShutdownHook(Thread { d.deleteRecursively() }) }

private class RealVault : VaultUnderTest {
    private val store = UserStore(JvmStoreFiles(directory()).openUser())
    private var secretKey: SecretKey = SecretKeySpec(ByteArray(32) { 1 }, "AES")
    private var uses = 0
    override var trouble: (Int) -> KeyTrouble = { KeyTrouble.None }
        set(value) {
            uses = 0
            field = value
        }

    private val vault = SecretVault(store) {
        when (trouble(uses++)) {
            KeyTrouble.None -> secretKey
            KeyTrouble.Invalidated -> throw KeyInvalidated()
            KeyTrouble.Locked -> throw InvalidKeyException("device locked")
            KeyTrouble.Busy -> throw ProviderException("the Keystore is busy", KeyStoreException("busy"))
            KeyTrouble.Unreachable -> throw IOException("the Keystore did not answer")
        }
    }

    override fun put(name: String, secret: String) = vault.put(name, secret)

    override fun read(name: String): VaultRead = try {
        vault.get(name)?.let { VaultRead.Found(it) } ?: VaultRead.Nothing
    } catch (_: VaultUnavailable) {
        VaultRead.TryLater
    }

    override fun damage(name: String) {
        val sealed = checkNotNull(store.secret(name))
        store.putSecret(name, Sealed(sealed.iv, sealed.ciphertext.clone().also { it[3] = (it[3].toInt() xor 1).toByte() }))
    }

    override fun changeKey() {
        secretKey = SecretKeySpec(ByteArray(32) { 2 }, "AES")
    }

    override fun isStored(name: String) = store.secret(name) != null
}

class VaultTest : VaultSuite(::RealVault) {
    private fun vault(key: () -> SecretKey): SecretVault {
        val store = UserStore(JvmStoreFiles(directory()).openUser())
        SecretVault(store) { SecretKeySpec(ByteArray(32), "AES") }.put("token:e", "secret")
        return SecretVault(store, key)
    }

    @Test
    fun `it is tried again at once`() {
        var uses = 0
        assertEquals("secret", vault { if (uses++ == 0) throw ProviderException("busy") else SecretKeySpec(ByteArray(32), "AES") }.get("token:e"))
    }

    @Test
    fun `Android's own word for a key that is gone is known, also as a cause`() {
        val gone = android.security.keystore.KeyPermanentlyInvalidatedException()
        assertNull(vault { throw gone }.get("token:e"))
        assertNull(vault { throw ProviderException(InvalidKeyException(gone)) }.get("token:e"))
        assertThrows(VaultUnavailable::class.java) { vault { throw InvalidKeyException("locked") }.get("token:e") }
    }

    @Test
    fun `what it throws says of which kind and nothing else`() {
        val e = assertThrows(VaultUnavailable::class.java) { vault { throw InvalidKeyException("a secret") }.put("token:e", "newer") }
        assertEquals("java.security.InvalidKeyException", e.message)
        assertNull(e.cause)
    }
}

private class RealUserFile(directory: File) : UserFileUnderTest {
    private val driver = JvmStoreFiles(directory).openUser()
    private val store = UserStore(driver)
    private val rows = store.outbox("e")

    private fun command(id: String, payload: String = "") = OutboxCommand(id, "thread", "m-$id", payload)

    override fun secureDelete() = driver.pragma("secure_delete").toInt()

    override fun putCommand(id: String, payload: String, state: String) = rows.writeAll(listOf(OutboxRow(command(id, payload), state)))

    override fun setState(id: String, state: String) = rows.writeAll(listOf(OutboxRow(command(id), state)))

    override fun deleteCommand(id: String) = rows.delete(id)

    override fun putToken(name: String, sealed: ByteArray) = store.putSecret(name, Sealed(ByteArray(12), sealed))

    override fun deleteToken(name: String) = store.deleteSecret(name)

    override fun close() = store.close()
}

class SecureDeleteTest : SecureDeleteSuite(::RealUserFile)

private class RealOutboxFile : OutboxFileUnderTest {
    private val files = JvmStoreFiles(directory())
    private val opened = ArrayList<UserStore>()

    override fun open(): OutboxStore {
        val store = UserStore(files.openUser()).also { opened += it }.outbox("e")
        return object : OutboxStore {
            private fun row(row: StoredCommand) = OutboxRow(with(row.command) { OutboxCommand(commandId, threadId, messageId, payload) }, row.state)

            private fun out(row: OutboxRow) = StoredCommand(with(row.command) { OutgoingCommand(commandId, threadId, messageId, payload) }, row.state)

            override fun write(row: StoredCommand) = writeAll(listOf(row))

            override fun writeAll(rows: List<StoredCommand>) = store.writeAll(rows.map(::row))

            override fun delete(commandId: String) = store.delete(commandId)

            override fun readAll() = store.readAll().map(::out)

            override fun keys() = store.keys().map { RowKey(it.commandId, it.threadId) }

            override fun read(commandId: String) = try {
                store.read(commandId)?.let(::out)
            } catch (_: Exception) {
                throw RowUnreadable(commandId)
            }
        }
    }

    /** SQLite has no row that is too large for it: the text is taken away, which the schema forbids. */
    override fun spoil(commandId: String) {
        close()
        DriverManager.getConnection("jdbc:sqlite:${files.user.path}").use { connection ->
            connection.createStatement().use { s ->
                s.execute("PRAGMA writable_schema = ON")
                s.execute("UPDATE sqlite_master SET sql = replace(sql, 'payload TEXT NOT NULL', 'payload TEXT') WHERE name = 'outbox'")
            }
        }
        DriverManager.getConnection("jdbc:sqlite:${files.user.path}").use { connection ->
            connection.createStatement().use { it.execute("UPDATE outbox SET payload = NULL WHERE command_id = '$commandId'") }
        }
    }

    override fun close() {
        opened.forEach { it.close() }
        opened.clear()
    }
}

class OutboxRowsOnDiskTest : OutboxRowsSuite(::RealOutboxFile)
