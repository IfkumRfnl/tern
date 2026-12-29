package dev.terncode.store

import dev.terncode.protocol.decode.direct.DirectDecoder
import dev.terncode.store.jvm.JvmStoreFiles
import dev.terncode.sync.outbox.Effect
import dev.terncode.sync.outbox.NewCommand
import dev.terncode.sync.outbox.Outbox
import dev.terncode.sync.outbox.OutboxCommand
import dev.terncode.sync.outbox.OutboxPorts
import dev.terncode.sync.outbox.OutboxTransport
import dev.terncode.sync.shell.ShellInput
import java.io.File
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** PLAN.md 2.2 rows 11, 12 and 14 on the JVM with the real files. The phone decides about budgets; these are the PC's numbers. */
class StoreTimingTest {
    @TempDir
    lateinit var directory: Path

    private fun note(text: String) {
        println("TC_EVIDENCE $text")
        File("build/store-timings.txt").apply { parentFile.mkdirs() }.appendText(text + "\n")
    }

    private fun rig(name: String) = CacheRig(JvmStoreFiles(File(directory.toFile(), name)))

    private fun millis(work: () -> Unit): Double {
        val start = System.nanoTime()
        work()
        return (System.nanoTime() - start) / 1e6
    }

    private fun List<Double>.text() = sorted().let { "p50 %.2f p90 %.2f max %.2f ms".format(it[it.size / 2], it[it.size * 9 / 10], it.last()) }

    @Test
    fun `row 12, a shell of 1000 threads`() {
        val body = Wire.shell((1..1_000).map { Wire.thread(it, pad = 1_300) })
        val decode = ArrayList<Double>()
        val write = ArrayList<Double>()
        val load = ArrayList<Double>()
        for (round in 1..15) rig("cold-$round").use { rig ->
            val shell = rig.session()
            val item = Wire.snapshotItem(body)
            decode += millis { shell.receive(item) }
            write += millis { shell.session.flush(); rig.store.flush() }
            assertEquals(emptyList<String>(), rig.problems)
            load += millis { assertEquals(1_000, rig.shell()?.data?.threads?.size) }
            if (round == 1) note("row 12, first in a process: decode and apply %.1f, store %.1f, read back %.1f ms, %d characters".format(decode[0], write[0], load[0], item.length))
        }
        note("row 12, decode and apply: ${decode.drop(5).text()}; store: ${write.drop(5).text()}; sum of the medians %.1f ms (budget 250)".format(decode.drop(5).sorted()[5] + write.drop(5).sorted()[5]))
        note("read the inbox of 1000 threads back: ${load.drop(5).text()}")
    }

    @Test
    fun `row 11, 200 replayed events`() = rig("resume").use { rig ->
        val shell = rig.session()
        shell.receive(Wire.snapshotItem(Wire.shell((1..1_000).map { Wire.thread(it, pad = 1_300) })))
        shell.session.flush()
        rig.store.flush()
        var sequence = 1_000L
        val apply = ArrayList<Double>()
        val store = ArrayList<Double>()
        repeat(30) { round ->
            val texts = (1..200).map { Wire.updated(++sequence, Wire.thread(it * 5, "N$round", pad = 1_300)) }
            apply += millis { shell.receive(*texts.toTypedArray()) }
            store += millis { shell.session.flush(); rig.store.flush() }
        }
        note("row 11, decode and apply 200 events on 1000 rows: ${apply.drop(10).text()} (budget 30); the batch written behind it: ${store.drop(10).text()}")
    }

    @Test
    fun `row 14, a message is stored`() {
        val store = UserStore(JvmStoreFiles(File(directory.toFile(), "send")).openUser())
        var n = 0
        val outbox = Outbox(OutboxPorts(object : OutboxTransport { override fun send(command: OutboxCommand) = Unit }, store.outbox("e"), System::currentTimeMillis, { "$it-${++n}" }))
        outbox.connected()
        fun send() = millis { outbox.submit(NewCommand("thread-${n % 40}", Effect.Receipt) { c, _ -> """{"commandId":"$c","text":"${"x".repeat(500)}"}""" }) }
        val first = send()
        repeat(50) { send() }
        val full = List(300) { send() }
        note("row 14, enqueue and persist, synchronous=FULL: first %.2f ms, then ${full.text()} (budget 5)".format(first))
        compare(store)
        store.close()
    }

    /** What FULL costs against NORMAL, on the same disk. */
    private fun compare(full: UserStore) {
        val files = JvmStoreFiles(File(directory.toFile(), "normal"))
        val driver = files.openUser()
        driver.execute(null, "PRAGMA synchronous = NORMAL", 0)
        val normal = UserStore(driver)
        fun one(store: UserStore, n: Int) = millis { store.outbox("x").writeAll(listOf(dev.terncode.sync.outbox.OutboxRow(OutboxCommand("c-$n", "t", "m", "x".repeat(600)), "s"))) }
        repeat(50) { one(normal, it); one(full, it) }
        val a = List(200) { one(normal, 100 + it) }
        val b = List(200) { one(full, 100 + it) }
        note("one outbox row: synchronous=NORMAL ${a.text()}; FULL ${b.text()}")
        normal.close()
    }

    /** Why the messages have a file of their own. */
    @Test
    fun `row 14, while a large shell is written`() = rig("both").use { rig ->
        val shell = rig.session()
        val store = UserStore(JvmStoreFiles(File(directory.toFile(), "both")).openUser())
        val over = AtomicBoolean()
        val body = (1..1_000).map { Wire.thread(it, pad = 1_300) }
        val writer = Thread {
            var sequence = 1L
            while (!over.get()) {
                shell.receive(Wire.snapshotItem(Wire.shell(body, ++sequence)), Wire.updated(++sequence, Wire.thread(1, "s$sequence")))
                shell.session.flush()
                rig.store.flush()
            }
        }.apply { start() }
        var n = 0
        val times = List(300) { Thread.sleep(3); millis { store.outbox("x").writeAll(listOf(dev.terncode.sync.outbox.OutboxRow(OutboxCommand("c-${n++}", "t", "m", "x".repeat(600)), "s"))) } }
        over.set(true)
        writer.join()
        note("row 14, while shells of 1000 threads are written to the cache file: ${times.text()}")
        store.close()
    }

    @Test
    fun `the launch read and a window`() {
        rig("launch").use { rig ->
            rig.session().apply {
                receive(Wire.snapshotItem(Wire.shell((1..1_000).map { Wire.thread(it, pad = 1_300) })))
                session.flush()
            }
            rig.store.saveLaunch(LaunchScreen("thread", "e", "thread-3"))
            rig.store.saveTail("e", "thread-3", ThreadTail(9, 1, null, ByteArray(100_000)))
        }
        val open = List(15) { val rig = rig("launch"); millis { assertEquals(40, rig.store.launch(1).get().inbox.size) }.also { rig.close() } }
        note("open the cache and read the launch state (40 rows, tail of 100 kB): first %.1f ms, then ${open.drop(5).text()}".format(open[0]))
        rig("launch").use { rig ->
            val window = Wire.cached("t", 1, 500) { n -> "Words that repeat themselves, as code and prose do. $n ".repeat(18) }
            val size = window.encode().length
            val save = List(20) { millis { rig.env().save(window); rig.store.flush() } }
            val load = List(20) { millis { rig.thread("t") } }
            note("a window of $size characters: encode, deflate and store ${save.drop(8).text()}; read, inflate and decode ${load.drop(8).text()}")
            assertEquals(1, DirectDecoder.threadSnapshot(window.encode()).snapshotSequence)
            assertEquals(true, runCatching { ShellInput.decode("{}") }.isFailure)
        }
    }
}
