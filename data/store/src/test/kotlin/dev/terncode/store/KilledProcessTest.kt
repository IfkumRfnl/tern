package dev.terncode.store

import dev.terncode.store.jvm.JvmStoreFiles
import dev.terncode.sync.outbox.Effect
import dev.terncode.sync.outbox.NewCommand
import dev.terncode.sync.outbox.Outbox
import dev.terncode.sync.outbox.OutboxCommand
import dev.terncode.sync.outbox.OutboxPorts
import dev.terncode.sync.outbox.OutboxReply
import dev.terncode.sync.outbox.OutboxRow
import dev.terncode.sync.outbox.OutboxStatus
import dev.terncode.sync.outbox.OutboxStore
import dev.terncode.sync.outbox.OutboxTransport
import java.io.File
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * The app that is killed: submits, sends and confirms messages in its own process and tells each step on its output.
 * Arguments: directory, the step at which it ends itself (-1: it waits to be killed).
 */
object Victim {
    private var step = 0
    private var endAt = -1

    private fun point() {
        if (step++ == endAt) Runtime.getRuntime().halt(137)
    }

    private fun tell(line: String) {
        System.out.write("$line\n".toByteArray())
        System.out.flush()
    }

    @JvmStatic
    fun main(args: Array<String>) {
        endAt = args[1].toInt()
        val stored = UserStore(JvmStoreFiles(File(args[0])).openUser()).outbox("env-1")
        val store = object : OutboxStore {
            override fun writeAll(rows: List<OutboxRow>) {
                point()
                stored.writeAll(rows)
                point()
            }

            override fun delete(commandId: String) {
                point()
                tell("forget $commandId")
                stored.delete(commandId)
                point()
            }

            override fun readAll() = stored.readAll()
        }
        val transport = object : OutboxTransport {
            override fun send(command: OutboxCommand) {
                point()
                tell("sent ${command.commandId}")
                point()
            }
        }
        val random = Random(args[1].toInt())
        val outbox = Outbox(OutboxPorts(transport, store, System::currentTimeMillis, { "$it-${random.nextLong().toULong()}-${System.nanoTime()}" }))
        outbox.connected()
        tell("ready")
        for (n in 1..100_000) {
            val id = outbox.submit(NewCommand("thread-${n % 7}", if (n % 3 == 0) Effect.Receipt else Effect.Message) { c, m -> "{\"c\":\"$c\",\"m\":\"$m\",\"n\":$n}" })
            tell("submitted $id")
            if (n % 2 == 0) outbox.reply(id, if (n % 4 == 0) OutboxReply.Refused("no") else OutboxReply.Accepted(n.toLong()))
        }
    }
}

/** A process that is ended for real, at chosen steps and at any time; what it had told must be in the file. */
class KilledProcessTest {
    @TempDir
    lateinit var directory: Path

    private fun start(at: File, step: Int): Process = ProcessBuilder(
        File(System.getProperty("java.home"), "bin/java").path, "-Xmx64m", "-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1",
        "-cp", System.getProperty("java.class.path"), "dev.terncode.store.Victim", at.path, step.toString(),
    ).redirectError(File(at.parentFile, "${at.name}.err")).start()

    /** Everything that was told before the end. */
    private fun run(at: File, step: Int, killAfterMillis: Long?): List<String> {
        at.mkdirs()
        val process = start(at, step)
        val told = ArrayList<String>()
        val reading = Thread { process.inputReader().forEachLine { synchronized(told) { told += it } } }.apply { start() }
        if (killAfterMillis != null) {
            while (synchronized(told) { "ready" !in told } && process.isAlive) Thread.sleep(2)
            Thread.sleep(killAfterMillis)
            process.destroyForcibly()
        }
        assertTrue(process.waitFor(30, TimeUnit.SECONDS), "the victim ended")
        reading.join(5_000)
        assertNotEquals(0, process.exitValue(), File(at.parentFile, "${at.name}.err").readText())
        return synchronized(told) { told.toList() }
    }

    private fun check(at: File, told: List<String>) {
        fun ids(what: String) = told.filter { it.startsWith("$what ") }.map { it.substringAfter(' ') }
        UserStore(JvmStoreFiles(at).openUser()).use { store ->
            val rows = store.outbox("env-1").readAll()
            val known = rows.map { it.command.commandId }
            val forgotten = ids("forget").toSet()
            for (id in ids("submitted") + ids("sent")) if (id !in forgotten) assertTrue(id in known, "$id was told and is not in the file")
            assertEquals(ids("submitted").filter { it in known }, known.filter { it in ids("submitted") }, "the order")
            for (row in rows) assertTrue("\"c\":\"${row.command.commandId}\"" in row.command.payload, "the whole payload")
            // Sent ones never look as if they were never sent: they would go out again without being looked up.
            val outbox = Outbox(OutboxPorts(object : OutboxTransport { override fun send(command: OutboxCommand) = error("not connected") }, store.outbox("env-1"), System::currentTimeMillis, { it }))
            for (id in ids("sent")) if (id !in forgotten) assertNotEquals(OutboxStatus.Queued, outbox.status(id))
            assertFalse(rows.any { it.state.isEmpty() })
        }
    }

    @Test
    fun `ended at every one of the first steps`() {
        for (step in 0 until STEPS) File(directory.toFile(), "step-$step").let { check(it, run(it, step, null)) }
        println("TC_EVIDENCE killed process: ended at each of the first $STEPS steps, 0 lost")
    }

    @Test
    fun `killed at any time`() {
        val random = Random(1)
        var submitted = 0
        for (round in 1..KILLS) {
            val at = File(directory.toFile(), "kill-$round")
            val told = run(at, -1, random.nextLong(0, 250))
            submitted += told.count { it.startsWith("submitted") }
            check(at, told)
        }
        println("TC_EVIDENCE killed process: $KILLS kills, $submitted submitted messages, 0 lost")
    }

    private companion object {
        const val STEPS = 24
        const val KILLS = 25
    }
}
