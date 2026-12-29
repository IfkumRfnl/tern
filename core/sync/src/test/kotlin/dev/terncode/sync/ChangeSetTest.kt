package dev.terncode.sync

import dev.terncode.sync.Synthetic.SYNCHRONIZED
import dev.terncode.sync.Synthetic.THREAD
import dev.terncode.sync.Synthetic.send
import dev.terncode.sync.shell.CachedShell
import dev.terncode.sync.shell.ShellChange
import dev.terncode.sync.shell.ShellData
import dev.terncode.sync.shell.ShellInput
import dev.terncode.sync.shell.ShellSession
import dev.terncode.sync.thread.CachedThread
import dev.terncode.sync.thread.ChangeLog
import dev.terncode.sync.thread.RecordKind
import dev.terncode.sync.thread.RowSplice
import dev.terncode.sync.thread.ThreadChange
import dev.terncode.sync.thread.ThreadData
import dev.terncode.sync.thread.ThreadSession
import dev.terncode.sync.thread.ThreadState
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A change that is told or saved must never say less than what differs: whoever trusts it would show or keep old rows. */
class ChangeSetTest {
    /** The old rows with the splices done and the replaced ones taken from the new rows must be the new rows. */
    private fun <T> check(before: List<T>, after: List<T>, change: ThreadChange, what: String) {
        if (change.everything) return
        val rows = ArrayList<T?>(before)
        for (splice in change.splices) {
            assertTrue(splice.at + splice.removed <= rows.size, "$what: $splice of ${rows.size}")
            rows.subList(splice.at, splice.at + splice.removed).clear()
            rows.addAll(splice.at, List(splice.inserted) { null })
        }
        assertEquals(after.size, rows.size, "$what: ${change.splices}")
        val replaced = change.replacedRows.toSet()
        assertEquals(change.replacedRows.sorted(), change.replacedRows.toList())
        for (at in after.indices) {
            if (rows[at] == null || at in replaced) assertTrue(rows[at] != null || at !in replaced, "$what: $at is inserted and replaced")
            else assertSame(after[at], rows[at], "$what: row $at, ${change.splices} ${change.replacedRows.toList()}")
        }
    }

    private class Model(private val random: Random, private val log: ChangeLog) {
        var rows: List<Any> = List(random.nextInt(60)) { Any() }

        fun step() {
            val at = random.nextInt(rows.size + 1)
            when (random.nextInt(5)) {
                0, 1 -> if (at < rows.size) {
                    rows = rows.toMutableList().also { it[at] = Any() }
                    log.rowReplaced(at)
                }
                2 -> splice(rows.size, 0, 1)
                3 -> splice(at, 0, random.nextInt(4))
                else -> splice(at, random.nextInt(minOf(5, rows.size - at + 1)), random.nextInt(3))
            }
        }

        private fun splice(at: Int, removed: Int, inserted: Int) {
            rows = rows.take(at) + List(inserted) { Any() } + rows.drop(at + removed)
            log.rowsSpliced(RowSplice(at, removed, inserted))
        }
    }

    @Test
    fun `splices and replaced rows make the new list out of the old one, also when changes are added up`() {
        for (seed in 1..600) {
            val random = Random(seed)
            val log = ChangeLog()
            val model = Model(random, log)
            val first = model.rows
            var sum = ThreadChange.EMPTY
            val moved = ChangeLog()
            repeat(random.nextInt(1, 8)) {
                val before = model.rows
                repeat(random.nextInt(0, if (seed % 5 == 0) 120 else 9)) { model.step() }
                val change = log.take()
                check(before, model.rows, change, "seed $seed")
                sum += change
                ChangeLog().also { it.add(change) }.moveTo(moved)
            }
            check(first, model.rows, sum, "seed $seed, sum")
            check(first, model.rows, moved.take(), "seed $seed, moved")
        }
    }

    @Test
    fun `what is far apart is told apart, and much is told roughly`() {
        val log = ChangeLog()
        log.rowsSpliced(RowSplice(10, 0, 1))
        log.rowsSpliced(RowSplice(11, 0, 1))
        log.rowsSpliced(RowSplice(50, 2, 0))
        assertEquals(listOf(RowSplice(10, 0, 2), RowSplice(50, 2, 0)), log.take().splices)
        repeat(100) { log.rowsSpliced(RowSplice(it * 10, 1, 0)) }
        repeat(200) { log.rowReplaced(it * 3) }
        val rough = log.take()
        assertTrue(rough.splices.size <= 16 && rough.replacedRows.size <= 64)
        repeat(5_000) { log.record(RecordKind.Message, "m-$it") }
        assertTrue(log.take().everything, "bounded")
        assertTrue(log.take().isEmpty)
    }

    /** Threads: every state that is told, against the one told before. */
    private class Told {
        var last: ThreadState = ThreadState.EMPTY
    }

    @Test
    fun `a thread tells what changed, whatever happens to it`() {
        for (seed in 1..40) {
            val random = Random(seed)
            val transport = FakeTransport()
            val told = Told()
            val session = ThreadSession(THREAD, SyncPorts(transport, FakeHttp(), FakeStore(), FakeClock())) { state, change ->
                val before = told.last.data
                val after = state.data
                if (before != null && after != null) check(before.rows, after.rows, change, "seed $seed")
                if (before != null && after != null) checkRecords(before, after, change)
                told.last = state
            }
            session.open()
            session.connected(true)
            transport.threadSinks.last().send(Synthetic.snapshot(items = 20, runs = Synthetic.run() + "," + Synthetic.run("run-2", "queued")), SYNCHRONIZED)
            var sequence = 1_000L
            repeat(60) { transport.threadSinks.last().send(*Array(1 + random.nextInt(4)) { event(random, ++sequence) }) }
        }
    }

    private fun event(random: Random, sequence: Long): String {
        val n = 1 + random.nextInt(40)
        return when (random.nextInt(6)) {
            0, 1 -> Synthetic.event(sequence, "turn-item.updated", Synthetic.item(n, "S$sequence").replace("\"runId\":\"run-1\"", "\"runId\":\"run-${1 + n % 2}\""))
            2 -> Synthetic.event(sequence, "turn-item.updated", Synthetic.item(n, "Moved").replace("\"ordinal\":$n", "\"ordinal\":${random.nextInt(60)}"))
            3 -> Synthetic.event(sequence, "message.updated", Synthetic.message(n, "S$sequence"))
            4 -> Synthetic.event(sequence, "run.updated", Synthetic.run("run-${1 + random.nextInt(2)}", listOf("running", "queued", "rolled_back", "completed").random(random)))
            else -> Synthetic.event(sequence, "thread.metadata-updated", Synthetic.thread("T$sequence"))
        }
    }

    private fun checkRecords(before: ThreadData, after: ThreadData, change: ThreadChange) {
        if (change.everything) return
        assertTrue(before.thread === after.thread || change.thread)
        for (kind in RecordKind.entries) {
            val old = before.records[kind].associateBy { it.id }
            for (record in after.records[kind]) if (old[record.id] !== record) assertTrue(change.records.any { it.kind == kind && it.id == record.id }, "${record.id} is not named")
        }
    }

    @Test
    fun `what is saved of a thread names everything since the save before`() {
        for (seed in 1..20) {
            val random = Random(seed)
            val transport = FakeTransport()
            val clock = FakeClock()
            var last: CachedThread? = null
            val store = object : FakeStore() {
                override fun saveThread(thread: CachedThread, change: ThreadChange) {
                    val before = last
                    if (before == null) assertTrue(change.everything, "nothing is known of what the store has")
                    else {
                        check(before.data.rows, thread.data.rows, change, "seed $seed")
                        checkRecords(before.data, thread.data, change)
                    }
                    last = thread
                    saves += thread
                }
            }
            val session = ThreadSession(THREAD, SyncPorts(transport, FakeHttp(), store, clock)) { _, _ -> }
            session.open()
            session.connected(true)
            transport.threadSinks.last().send(Synthetic.snapshot(items = 20, runs = Synthetic.run(status = "completed") + "," + Synthetic.run("run-2", "queued")), SYNCHRONIZED)
            var sequence = 1_000L
            repeat(200) {
                transport.threadSinks.last().send(event(random, ++sequence))
                if (random.nextInt(4) == 0) clock.advance(random.nextLong(12_000))
                if (random.nextInt(40) == 0) session.flush()
            }
            session.close()
            assertTrue(store.saves.size > 5, "${store.saves.size}")
        }
    }

    private fun row(n: Int, title: String) = """{"id":"t$n","projectId":"p","title":"$title","status":"idle","updatedAt":"2026-06-20T00:00:00.000Z"}"""

    private fun shellSnapshot(sequence: Long, count: Int) =
        """{"kind":"snapshot","snapshot":{"schemaVersion":2,"snapshotSequence":$sequence,"threads":[${(1..count).joinToString(",") { row(it, "S") }}],"archivedThreads":[],"projects":[{"id":"p","title":"P","workspaceRoot":"/p"}]}}"""

    @Test
    fun `what is saved of the inbox names every row since the save before`() {
        for (seed in 1..20) {
            val random = Random(seed)
            val transport = FakeTransport()
            val clock = FakeClock()
            val store = object : FakeStore() {
                override fun saveShell(shell: CachedShell, change: ShellChange) {
                    this.shell?.let { if (!change.everything) checkShell(it.data, shell.data, change) } ?: assertTrue(change.everything)
                    super.saveShell(shell, change)
                }
            }
            val session = ShellSession(SyncPorts(transport, FakeHttp(), store, clock)) { _, _ -> }
            session.open()
            session.connected(null)
            var sequence = 100L
            transport.shellSinks.last().received(listOf(ShellInput.decode(shellSnapshot(sequence, 20)), ShellInput.decode(SYNCHRONIZED)))
            repeat(200) {
                val n = 1 + random.nextInt(30)
                val value = when (random.nextInt(12)) {
                    0 -> """{"kind":"thread.removed","sequence":${++sequence},"location":"active","threadId":"t$n"}"""
                    1 -> """{"kind":"project.updated","sequence":${++sequence},"project":{"id":"p$n","title":"P$sequence","workspaceRoot":"/p"}}"""
                    2 -> """{"kind":"project.removed","sequence":${++sequence},"projectId":"p$n"}"""
                    3 -> if (random.nextInt(20) == 0) shellSnapshot(++sequence, n) else SYNCHRONIZED
                    else -> """{"kind":"thread.updated","sequence":${++sequence},"location":"active","thread":${row(n, if (random.nextBoolean()) "S" else "N$sequence")}}"""
                }
                transport.shellSinks.last().received(listOf(ShellInput.decode(value)))
                if (random.nextInt(5) == 0) clock.advance(random.nextLong(12_000))
                if (random.nextInt(40) == 0) session.flush()
            }
            assertTrue(store.shellSaves > 5)
        }
    }

    private fun checkShell(before: ShellData, after: ShellData, change: ShellChange) {
        val old = before.threads.associateBy { it.id }
        val new = after.threads.associateBy { it.id }
        for (id in old.keys + new.keys) if (old[id] !== new[id]) assertTrue(id in change.threads, "$id is not named")
        val oldProjects = before.projects.associateBy { it.id }
        val newProjects = after.projects.associateBy { it.id }
        for (id in oldProjects.keys + newProjects.keys) if (oldProjects[id] !== newProjects[id]) assertTrue(id in change.projects, "$id is not named")
    }
}
