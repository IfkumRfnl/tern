package dev.terncode.store

import dev.terncode.store.jvm.JvmStoreFiles
import dev.terncode.sync.shell.ShellStatus
import java.nio.file.Path
import java.sql.DriverManager
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class CacheStoreTest {
    @TempDir
    lateinit var directory: Path

    private val files by lazy { JvmStoreFiles(directory.toFile()) }

    private fun <T> rig(rules: InboxRules = PlainInboxRules, work: CacheRig.() -> T): T = CacheRig(files, rules).use(work)

    private fun sql(vararg statements: String) = DriverManager.getConnection("jdbc:sqlite:${files.cache.path}").use { c -> c.createStatement().use { s -> statements.forEach(s::execute) } }

    private fun count(query: String): Long = DriverManager.getConnection("jdbc:sqlite:${files.cache.path}").use { c ->
        c.createStatement().use { s -> s.executeQuery(query).use { it.next(); it.getLong(1) } }
    }

    private fun threads(n: Int) = (1..n).map { Wire.thread(it) }

    private fun CacheRig.filled(n: Int = 5): ShellRig = session().also {
        it.receive(Wire.snapshotItem(Wire.shell(threads(n))), """{"kind":"synchronized"}""")
        it.session.flush()
        store.flush()
    }

    // The shell

    @Test
    fun `the inbox comes back whole, with what its rows descend from`() {
        rig { filled() }
        rig {
            val shell = checkNotNull(shell())
            assertEquals(100, shell.data.sequence)
            assertEquals((1..5).map { "thread-$it" }, shell.data.threads.map { it.id }.sorted())
            assertEquals("T3", shell.data.threads.single { it.id == "thread-3" }.title)
            assertEquals(listOf("Project 0", "Project 1", "Project 2"), shell.data.projects.map { it.title }.sorted())
            assertEquals("""{"root":"r1"}""", shell.data.projects.single { it.id == "p-1" }.repositoryIdentity?.text)
            assertEquals("""{"count":4}""", shell.data.olderSettled?.text)
            assertEquals(ShellRig.IDENTITY, shell.origin?.identity)
            assertEquals(1_000, shell.origin?.snapshotAt)
            assertEquals(emptyList<String>(), problems)
            val next = session()
            assertEquals(100, next.subscriptions.single().afterSequence, "a restart resumes from the cursor")
            assertTrue(next.subscriptions.single().httpSnapshotFallback)
        }
    }

    @Test
    fun `rows without a known origin are shown and not resumed`() {
        rig {
            session(identity = null).apply {
                receive(Wire.snapshotItem(Wire.shell(threads(2))))
                session.flush()
            }
            store.flush()
        }
        rig {
            assertNull(checkNotNull(shell()).origin)
            val next = session()
            assertEquals(2, next.state.data?.threads?.size)
            assertNull(next.subscriptions.single().afterSequence)
        }
    }

    @Test
    fun `only what changed is written, and what left is removed`() {
        var written = 0
        val counting = InboxRules { env, t, now -> PlainInboxRules.columns(env, t, now).also { written++ } }
        rig(counting) {
            val shell = filled(200)
            assertEquals(200, written)
            shell.receive(Wire.updated(101, Wire.thread(7, "Renamed")), Wire.removed(102, "thread-9"))
            shell.session.flush()
            store.flush()
            assertEquals(201, written, "one row of two hundred")
        }
        written = 0
        rig(counting) {
            val shell = session()
            assertEquals(199, shell.state.data?.threads?.size)
            assertEquals("Renamed", shell.state.data?.threads?.single { it.id == "thread-7" }?.title)
            shell.receive(Wire.updated(103, Wire.thread(8, "Also")))
            shell.session.flush()
            store.flush()
            assertEquals(1, written, "after a restart too")
        }
        assertEquals(199, count("SELECT count(*) FROM thread_shell"))
        assertEquals(103, count("SELECT snapshot_sequence FROM shell_cursor"))
    }

    @Test
    fun `a batch that fails half way leaves rows and cursor as they were, and the next one is whole`() {
        var failAt = -1
        var seen = 0
        val rules = InboxRules { env, t, now -> if (seen++ == failAt) error("disk full") else PlainInboxRules.columns(env, t, now) }
        rig(rules) {
            val shell = filled(5)
            seen = 0
            failAt = 2
            shell.receive(*(1..5).map { Wire.updated(100L + it, Wire.thread(it, "New $it")) }.toTypedArray())
            shell.session.flush()
            store.flush()
            assertEquals(1, problems.size)
            assertEquals(100, count("SELECT snapshot_sequence FROM shell_cursor"))
            assertEquals(0, count("SELECT count(*) FROM thread_shell WHERE title LIKE 'New%'"), "no row of a batch without its cursor")
            failAt = -1
            shell.receive(Wire.updated(110, Wire.thread(1, "Newest")))
            shell.session.flush()
            store.flush()
            assertEquals(110, count("SELECT snapshot_sequence FROM shell_cursor"))
            assertEquals(4, count("SELECT count(*) FROM thread_shell WHERE title LIKE 'New %'"), "what the failed batch had is not lost")
        }
    }

    @Test
    fun `whatever changes, however saves run together or fail, the file has the rows of its cursor`() {
        for (seed in 1..12) {
            val random = Random(seed)
            var isBroken = false
            val id = "e$seed"
            val rules = InboxRules { env, t, now -> if (isBroken && random.nextInt(4) == 0) error("disk full") else PlainInboxRules.columns(env, t, now) }
            var expected = emptyMap<String, String>()
            rig(rules) {
                val shell = session(id)
                shell.receive(Wire.snapshotItem(Wire.shell(threads(20))), """{"kind":"synchronized"}""")
                var sequence = 100L
                repeat(120) {
                    val n = 1 + random.nextInt(30)
                    when (random.nextInt(8)) {
                        0, 1 -> shell.receive(Wire.removed(++sequence, "thread-$n"))
                        2 -> if (random.nextInt(8) == 0) shell.receive(Wire.snapshotItem(Wire.shell(threads(n), ++sequence)))
                        3 -> isBroken = random.nextInt(3) == 0
                        else -> shell.receive(Wire.updated(++sequence, Wire.thread(n, "S$sequence")))
                    }
                    if (random.nextInt(3) == 0) shell.session.flush()
                    if (random.nextInt(6) == 0) store.flush()
                }
                isBroken = false
                shell.receive(Wire.updated(++sequence, Wire.thread(1, "Last")))
                shell.session.flush()
                store.flush()
                expected = shell.state.data!!.threads.associate { it.id to it.title }
            }
            rig { assertEquals(expected, shell(id)!!.data.threads.associate { it.id to it.title }, "seed $seed") }
        }
    }

    @Test
    fun `a killed process leaves a whole batch or none`() {
        val titles = (1..40)
        rig {
            val shell = filled(40)
            for (round in 1..10) {
                shell.receive(*titles.map { Wire.updated(100L * round + it, Wire.thread(it, "R$round")) }.toTypedArray())
                shell.session.flush()
                if (round % 2 == 0) store.flush()
                val copy = java.io.File(directory.toFile(), "copy-$round").apply { mkdirs() }
                for (name in listOf("cache.db", "cache.db-wal")) java.io.File(directory.toFile(), name).copyTo(java.io.File(copy, name))
                CacheRig(JvmStoreFiles(copy)).use { after ->
                    val found = checkNotNull(after.shell())
                    val rounds = found.data.threads.map { if (it.title.startsWith("T")) "T" else it.title }.toSet()
                    assertEquals(1, rounds.size, "rows of one batch: $rounds")
                    assertEquals(found.data.sequence, if (rounds.single().startsWith("R")) rounds.single().drop(1).toLong() * 100 + 40 else 100L)
                }
            }
        }
    }

    @Test
    fun `an inbox of another codec, or a damaged one, is dropped`() {
        val damages = listOf(
            "UPDATE shell_cursor SET schema_version = 0", "UPDATE shell_cursor SET head = '{}'", "UPDATE shell_cursor SET head = 'x'",
            "UPDATE thread_shell SET payload = substr(payload, 1, 20) WHERE thread_id = 'thread-2'", "UPDATE project SET payload = '[]' WHERE project_id = 'p-1'",
        )
        for (damage in damages) {
            rig { filled() }
            sql(damage)
            rig {
                assertNull(shell(), damage)
                store.flush()
                assertEquals(ShellStatus.Synchronizing, session().state.status)
                filled(3)
            }
            rig { assertEquals(3, shell()?.data?.threads?.size, damage) }
        }
    }

    @Test
    fun `machines are kept apart and removed alone`() {
        rig {
            filled(5)
            session("f").apply {
                receive(Wire.snapshotItem(Wire.shell(threads(2), 7)))
                session.flush()
            }
            env("f").save(Wire.cached("t", 1))
            env("e").save(Wire.cached("t", 2))
            store.removeEnvironment("e")
            store.flush()
            assertEquals(0, count("SELECT (SELECT count(*) FROM thread_shell WHERE env_id='e') + (SELECT count(*) FROM project WHERE env_id='e') + (SELECT count(*) FROM shell_cursor WHERE env_id='e') + (SELECT count(*) FROM thread_snapshot WHERE env_id='e')"))
            assertEquals(1, thread("t", "f")?.sequence)
        }
        rig { assertEquals(7, shell("f")?.data?.sequence) }
    }

    // Threads

    @Test
    fun `a window comes back with its cursor`() {
        rig { env().save(Wire.cached("t", 77, 20)) }
        rig {
            val found = checkNotNull(thread("t"))
            assertEquals(77, found.sequence)
            assertEquals("t", found.threadId)
            assertEquals(Wire.cached("t", 77, 20).encode(), found.encode())
            env().removeThread("t")
            assertNull(thread("t"), "before it is written")
        }
        rig { assertNull(thread("t")) }
    }

    @Test
    fun `the newest of several saves is kept, and a load finds it before it is written`() = rig {
        for (n in 1L..50L) {
            env().save(Wire.cached("t", n))
            assertEquals(n, thread("t")?.sequence)
        }
        env().removeThread("t")
        env().save(Wire.cached("t", 51))
        store.flush()
        store.flush()
        assertEquals(51, count("SELECT sequence FROM thread_snapshot"))
        assertEquals(51, thread("t")?.sequence)
    }

    @Test
    fun `a window of another codec, or a damaged one, is dropped`() {
        for (damage in listOf("codec_version = 0", "payload = substr(payload, 1, length(payload) / 2)", "payload = x'00'", "payload = zeroblob(400)", "payload = x''")) {
            rig { env().save(Wire.cached("t", 77)) }
            sql("UPDATE thread_snapshot SET $damage")
            rig {
                assertNull(thread("t"), damage)
                store.flush()
                assertEquals(0, count("SELECT count(*) FROM thread_snapshot"), damage)
            }
        }
    }

    @Test
    fun `a window larger than a row of Android may be is compressed below it, and one that cannot be is not kept`() = rig {
        val large = Wire.cached("large", 1, 500) { n -> "Words that repeat themselves, as code and prose do. $n ".repeat(70) }
        assertTrue(large.encode().length > 3_000_000)
        env().save(large)
        val random = Random(1)
        env().save(Wire.cached("noise", 1, 500) { String(CharArray(6_000) { 'a' + random.nextInt(26) + if (random.nextBoolean()) 0 else 'A' - 'a' }) })
        store.flush()
        assertEquals(large.encode(), thread("large")?.encode())
        assertTrue(count("SELECT max(length(payload)) FROM thread_snapshot") < 1_500_000)
        assertNull(thread("noise"))
    }

    @Test
    fun `at most 150 windows, the least recently opened go first`() {
        var now = 1L
        CacheRig(files, now = { now++ }).use { rig ->
            for (n in 1..150) rig.env().save(Wire.cached("t$n", 1)).also { rig.store.flush() }
            assertNotNull(rig.thread("t1"))
            rig.store.flush()
            rig.env().save(Wire.cached("t151", 1))
            rig.store.flush()
            assertNotNull(rig.thread("t1"))
            assertNull(rig.thread("t2"))
            assertNotNull(rig.thread("t3"))
            assertEquals(150, count("SELECT count(*) FROM thread_snapshot"))
        }
    }

    // The first frame

    @Test
    fun `the launch state is the screen, the first 40 rows in order and the tail of the open thread`() {
        rig({ env, t, now -> PlainInboxRules.columns(env, t, now).let { InboxColumns(it.bucket, it.sortKey, t.id == "thread-3", "line of ${t.id}") } }) {
            session().apply {
                receive(Wire.snapshotItem(Wire.shell((1..59).map { Wire.thread(it, settled = it > 55) })))
                session.flush()
            }
            store.saveLaunch(LaunchScreen("thread", "e", "thread-3"))
            store.saveTail("e", "thread-3", ThreadTail(9, 2, "anchor", byteArrayOf(1, 2, 3)))
            store.flush()
        }
        rig {
            val launch = store.launch(renderVersion = 2).get()
            assertEquals(LaunchScreen("thread", "e", "thread-3"), launch.screen)
            assertEquals((55 downTo 16).map { "thread-$it" }, launch.inbox.map { it.threadId })
            assertEquals("line of thread-20", launch.inbox.single { it.threadId == "thread-20" }.place.line)
            assertEquals("thread-1", launch.inbox.single { it.threadId == "thread-30" }.about.parentThreadId)
            assertArrayEquals(byteArrayOf(1, 2, 3), checkNotNull(launch.tail).payload)
            assertNull(store.launch(renderVersion = 3).get().tail, "a tail of another render version is not drawn")
        }
    }

    @Test
    fun `a first start, and a cache that is no database, find nothing and go on`() {
        rig { assertEquals(0, store.launch(1).get().inbox.size) }
        files.cache.writeBytes(Random(1).nextBytes(9_000))
        java.io.File(files.cache.path + "-wal").delete()
        rig {
            assertNull(store.launch(1).get().screen)
            filled(3)
            assertEquals(emptyList<String>(), problems)
        }
        sql("PRAGMA user_version = 77")
        rig {
            assertNull(shell(), "a cache of another version")
            filled(2)
        }
        rig { assertEquals(2, shell()?.data?.threads?.size) }
    }

    @Test
    fun `without a cache the app goes on`() {
        val broken = object : StoreFiles by files {
            override fun openCacheWriter() = error("no space")
        }
        val problems = ArrayList<String>()
        CacheStore(broken, DIRECT, problems = { what, _ -> problems += what }).use { store ->
            val env = store.environment("e", DIRECT)
            assertNull(answer { env.loadShell(it) })
            assertNull(answer { env.loadThread("t", it) })
            env.save(Wire.cached("t", 1))
            store.flush()
            assertEquals(0, store.launch(1).get().inbox.size)
            assertEquals(listOf("open the cache"), problems)
        }
    }

    @Test
    fun `an answer after the machine's thread has ended is dropped`() = rig {
        val over = store.environment("e") { throw java.util.concurrent.RejectedExecutionException() }
        over.loadThread("t") { error("told") }
        store.flush()
        assertNull(thread("t"))
    }
}
