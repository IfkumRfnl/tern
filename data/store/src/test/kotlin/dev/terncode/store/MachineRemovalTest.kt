package dev.terncode.store

import dev.terncode.store.jvm.JvmStoreFiles
import dev.terncode.sync.outbox.OutboxCommand
import dev.terncode.sync.outbox.OutboxRow
import java.nio.file.Path
import java.sql.DriverManager
import javax.crypto.spec.SecretKeySpec
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** T-0104e 4: the mark of a machine that is being connected, and what is left of one that was removed. */
class MachineRemovalTest {
    @TempDir
    lateinit var directory: Path

    private val files by lazy { JvmStoreFiles(directory.toFile()) }

    private fun <T> user(work: (UserStore) -> T): T = UserStore(files.openUser()).use(work)

    private fun row(id: String) = OutboxRow(OutboxCommand(id, "t", "m-$id", "{\"text\":\"words of $id\"}"), "state")

    private fun filled(user: UserStore, cache: CacheStore) {
        for (env in listOf("e", "f")) {
            user.putEnvironment(EnvironmentRecord(env, "Desk $env", "[]"))
            SecretVault(user) { KEY }.put("token:$env", "secret $env")
            user.outbox(env).writeAll(listOf(row("$env-1"), row("$env-2")))
            user.connectMark(env).set()
            cache.environment(env, DIRECT).save(Wire.cached("t", 1))
            cache.saveTail(env, "t", ThreadTail(1, 1, null, byteArrayOf(1)))
        }
        cache.saveLaunch(LaunchScreen("thread", "e", "t"))
        cache.flush()
    }

    @Test
    fun `nothing of a removed machine is left, and all of another`() {
        val rig = CacheRig(files)
        user { user ->
            filled(user, rig.store)
            val removal = MachineRemoval(user, rig.store)
            assertEquals(2, removal.undelivered("e"))
            removal.remove("e", listOf("token:e"))
            assertEquals(listOf("f"), user.environments().map { it.id })
            assertNull(user.secret("token:e"))
            assertNotNull(user.secret("token:f"))
            assertEquals(0, removal.undelivered("e"))
            assertEquals(2, removal.undelivered("f"))
            assertFalse(user.connectMark("e").isSet)
            assertTrue(user.connectMark("f").isSet)
            assertNull(rig.thread("t", "e"))
            assertEquals(1, rig.thread("t", "f")?.sequence)
            assertNull(rig.store.launch(1).get().screen, "the first frame is not that of a thread that is gone")
        }
        rig.close()
    }

    @Test
    fun `the first frame of another machine stays`() {
        val rig = CacheRig(files)
        user { user ->
            filled(user, rig.store)
            MachineRemoval(user, rig.store).remove("f", listOf("token:f"))
            assertEquals("e", rig.store.launch(1).get().screen?.environmentId)
        }
        rig.close()
    }

    @Test
    fun `a cache that cannot be written does not keep the token`() {
        val rig = CacheRig(files)
        user { user ->
            filled(user, rig.store)
            rig.store.close()
            runCatching { MachineRemoval(user, rig.store).remove("e", listOf("token:e")) }
            assertEquals(emptyList<String>(), listOfNotNull(user.secret("token:e")).map { "there" })
            assertEquals(listOf("f"), user.environments().map { it.id })
        }
    }

    @Test
    fun `a mark is on the disk when the call returns, for each machine`() {
        user { user ->
            assertFalse(user.connectMark("e").isSet)
            user.connectMark("e").set()
            user.connectMark("e").set()
            // As another process sees it.
            user { assertTrue(it.connectMark("e").isSet && !it.connectMark("f").isSet) }
            user.connectMark("f").clear()
            user.connectMark("e").clear()
        }
        user { assertFalse(it.connectMark("e").isSet) }
    }

    /** As the file was before T-0104e. */
    @Test
    fun `a file of before the mark is brought up to date and loses nothing`() {
        directory.toFile().mkdirs()
        DriverManager.getConnection("jdbc:sqlite:${files.user.path}").use { c ->
            c.createStatement().use { s ->
                for (sql in OLD) s.execute(sql)
            }
        }
        user {
            assertEquals(listOf("Desk"), it.environments().map { e -> e.label })
            assertEquals(listOf("a"), it.outbox("e").readAll().map { r -> r.command.commandId })
            it.connectMark("e").set()
        }
        user { assertTrue(it.connectMark("e").isSet) }
    }

    private companion object {
        val KEY = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")
        val OLD = listOf(
            "CREATE TABLE env (env_id TEXT NOT NULL PRIMARY KEY, label TEXT NOT NULL, tint INTEGER NOT NULL, enabled INTEGER NOT NULL, routes_json TEXT NOT NULL, descriptor_json TEXT, " +
                "server_version TEXT, last_ok_route TEXT, updated_at INTEGER NOT NULL)",
            "CREATE TABLE secret (key TEXT NOT NULL PRIMARY KEY, iv BLOB NOT NULL, ciphertext BLOB NOT NULL)",
            "CREATE TABLE outbox (seq INTEGER PRIMARY KEY AUTOINCREMENT, command_id TEXT NOT NULL UNIQUE, env_id TEXT NOT NULL, thread_id TEXT NOT NULL, message_id TEXT, payload TEXT NOT NULL, state TEXT NOT NULL)",
            "CREATE INDEX outbox_env ON outbox (env_id, seq)",
            "INSERT INTO env VALUES ('e', 'Desk', 0, 1, '[]', NULL, NULL, NULL, 1)",
            "INSERT INTO outbox (command_id, env_id, thread_id, message_id, payload, state) VALUES ('a', 'e', 't', 'm', '{}', 's')",
            "PRAGMA user_version = 1",
        )
    }
}
