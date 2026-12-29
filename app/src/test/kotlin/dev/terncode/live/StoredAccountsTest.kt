package dev.terncode.live

import dev.terncode.connect.Secret
import dev.terncode.store.SecretVault
import dev.terncode.store.UserStore
import dev.terncode.store.jvm.JvmStoreFiles
import java.io.IOException
import java.nio.file.Path
import java.security.GeneralSecurityException
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class StoredAccountsTest {
    @TempDir
    lateinit var directory: Path

    private var key: () -> SecretKey = { SecretKeySpec(ByteArray(32) { 7 }, "AES") }

    private fun <T> accounts(work: (StoredAccounts, UserStore) -> T): T = UserStore(JvmStoreFiles(directory.toFile()).openUser()).use { store -> work(StoredAccounts(store, SecretVault(store) { key() }), store) }

    @Test
    fun `an account is there after a restart, and erased whole without its neighbours`() {
        accounts { a, store ->
            SecretVault(store) { key() }.put("token:env-1", "paired")
            for (id in listOf("a", "a1", "a-1", "b")) {
                a.write(id, "device", Secret("device-of-$id"))
                a.write(id, "machine:env:1", Secret("machine-of-$id"))
            }
            a.write("b", "machine:env:1", null)
        }
        accounts { a, store ->
            assertEquals(setOf("a", "a1", "a-1", "b"), a.accounts().toSet())
            assertNull(a.read("b", "machine:env:1"))
            a.erase("a")
            assertEquals(setOf("a1", "a-1", "b"), a.accounts().toSet())
            assertNull(a.read("a", "device"))
            assertEquals("machine-of-a1", a.read("a1", "machine:env:1")?.reveal())
            assertEquals("device-of-a-1", a.read("a-1", "device")?.reveal())
            assertEquals("paired", SecretVault(store) { key() }.get("token:env-1"), "a pairing is no account's")
        }
    }

    @Test
    fun `nothing is readable in the files`() = accounts { a, _ ->
        a.write("a", "email", Secret("someone@example.test"))
        for (file in directory.toFile().listFiles().orEmpty()) assertFalse("someone@" in String(file.readBytes(), Charsets.ISO_8859_1), file.name)
    }

    @Test
    fun `a Keystore that fails for now loses nothing, and says only its kind`() = accounts { a, _ ->
        a.write("a", "session", Secret("s-1"))
        val good = key
        key = { throw GeneralSecurityException("s-1 in words") }
        val why = assertThrows(IOException::class.java) { a.read("a", "session") }
        assertFalse("s-1" in "$why ${why.cause}")
        assertThrows(IOException::class.java) { a.write("a", "session", Secret("s-2")) }
        key = good
        assertEquals("s-1", a.read("a", "session")?.reveal())
    }

    @Test
    fun `an id that would name something else is refused`() = accounts { a, _ ->
        for (id in listOf("", "a:b", "a b", "a%")) assertThrows(IllegalArgumentException::class.java) { a.erase(id) }
    }
}
