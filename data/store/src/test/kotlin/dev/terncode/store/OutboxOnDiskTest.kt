package dev.terncode.store

import dev.terncode.store.jvm.JvmStoreFiles
import dev.terncode.sync.outbox.Effect
import dev.terncode.sync.outbox.NewCommand
import dev.terncode.sync.outbox.Outbox
import dev.terncode.sync.outbox.OutboxCommand
import dev.terncode.sync.outbox.OutboxKey
import dev.terncode.sync.outbox.OutboxReply
import dev.terncode.sync.outbox.OutboxRow
import dev.terncode.sync.outbox.RefusalKind
import dev.terncode.testing.outbox.AnswerRequest
import dev.terncode.testing.outbox.CreateThread
import dev.terncode.testing.outbox.Intent
import dev.terncode.testing.outbox.OutboxChangesSuite
import dev.terncode.testing.outbox.OutboxCreateSuite
import dev.terncode.testing.outbox.OutboxDamagedRowSuite
import dev.terncode.testing.outbox.OutboxErrorSuite
import dev.terncode.testing.outbox.OutboxFailedLookUpSuite
import dev.terncode.testing.outbox.OutboxFaultSuite
import dev.terncode.testing.outbox.OutboxLookUpSuite
import dev.terncode.testing.outbox.OutboxPorts
import dev.terncode.testing.outbox.OutboxRefusalSuite
import dev.terncode.testing.outbox.OutboxRejectedSuite
import dev.terncode.testing.outbox.OutboxRequestSuite
import dev.terncode.testing.outbox.OutboxSendAgainSuite
import dev.terncode.testing.outbox.OutboxSizeSuite
import dev.terncode.testing.outbox.OutboxStore
import dev.terncode.testing.outbox.OutboxTimeSuite
import dev.terncode.testing.outbox.OutboxUnderTest
import dev.terncode.testing.outbox.OutboxUserSuite
import dev.terncode.testing.outbox.OutboxWindowSuite
import dev.terncode.testing.outbox.OutgoingCommand
import dev.terncode.testing.outbox.Reply
import dev.terncode.testing.outbox.SendMessage
import dev.terncode.testing.outbox.ShownCommand
import dev.terncode.testing.outbox.SimulatedCrash
import dev.terncode.testing.outbox.Status
import dev.terncode.testing.outbox.StopRun
import dev.terncode.testing.outbox.StoredCommand
import dev.terncode.testing.outbox.ThreadFacts
import dev.terncode.testing.outbox.Wanted
import java.io.File
import java.nio.file.Files
import java.util.WeakHashMap
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals

// The outbox suites of :core:testing with the rows in a real file. A crash of the suite ends the process as far as the
// file goes: the next start opens a copy that was made while the old connection was open, with its write-ahead log.

class OutboxUserOnDiskTest : OutboxUserSuite(Disks::start)

class OutboxLookUpOnDiskTest : OutboxLookUpSuite(Disks::start)

class OutboxRequestOnDiskTest : OutboxRequestSuite(Disks::start)

class OutboxErrorOnDiskTest : OutboxErrorSuite(Disks::start)

class OutboxDamagedRowOnDiskTest : OutboxDamagedRowSuite(Disks::start)

class OutboxChangesOnDiskTest : OutboxChangesSuite(Disks::start)

class OutboxWindowOnDiskTest : OutboxWindowSuite(Disks::start)

class OutboxSendAgainOnDiskTest : OutboxSendAgainSuite(Disks::start)

class OutboxRefusalOnDiskTest : OutboxRefusalSuite(Disks::start)

class OutboxRejectedOnDiskTest : OutboxRejectedSuite(Disks::start)

class OutboxFailedLookUpOnDiskTest : OutboxFailedLookUpSuite(Disks::start)

class OutboxSizeOnDiskTest : OutboxSizeSuite(Disks::start)

class OutboxTimeOnDiskTest : OutboxTimeSuite(Disks::start)

class OutboxCreateOnDiskTest : OutboxCreateSuite(Disks::start)

/** One scenario per kind of failure; every point and the seeds are in memory, in core/sync. */
class OutboxFaultOnDiskTest : OutboxFaultSuite(Disks::start, isFull = false) {
    companion object {
        @JvmStatic
        @AfterAll
        fun report() = println("TC_EVIDENCE outbox on disk: ${Disks.restarts} restarts from a copied file, ${Disks.writes} committed transactions")
    }
}

/** One file per world; the world is known by its store. */
object Disks {
    private val disks = WeakHashMap<OutboxStore, Disk>()
    var restarts = 0
    var writes = 0

    fun start(ports: OutboxPorts): OutboxUnderTest {
        val disk = disks.getOrPut(ports.store) { Disk() }
        disk.restart()
        // The suite's own rows that cannot be read are there, and say nothing else.
        val known = ports.store.keys().mapNotNull { runCatching { ports.store.read(it.commandId) }.getOrNull() }
        disk.inject(known, ports.store.keys().map { it.commandId }.toSet())
        val stored = disk.rows().map { StoredCommand(out(it.command), it.state) }
        val ids = known.map { it.command.commandId }.toSet()
        assertEquals(known.map(::readable), stored.filter { it.command.commandId in ids }, "the file against the rows the suite knows of")
        assertEquals(ports.store.keys().map { it.commandId }, stored.map { it.command.commandId }, "which rows there are")
        return DiskOutbox(ports, disk)
    }

    /** SQLite keeps UTF-8: half a character comes back as a question mark. */
    private fun readable(row: StoredCommand) = row.copy(state = String(row.state.toByteArray()))

    fun out(c: OutboxCommand) = OutgoingCommand(c.commandId, c.threadId, c.messageId, c.payload)
}

class Disk {
    private var directory: File? = null
    private var store: UserStore? = null

    fun restart() {
        val before = directory
        val next = Files.createTempDirectory("tern-outbox").toFile()
        Runtime.getRuntime().addShutdownHook(Thread { next.deleteRecursively() })
        if (before != null) {
            for (name in listOf("user.db", "user.db-wal")) File(before, name).takeIf { it.exists() }?.copyTo(File(next, name))
            store?.close()
            before.deleteRecursively()
            Disks.restarts++
        }
        directory = next
        store = UserStore(JvmStoreFiles(next).openUser())
    }

    private val outbox get() = checkNotNull(store).outbox(ENV)

    fun rows() = outbox.readAll()

    fun write(rows: List<OutboxRow>) {
        Disks.writes++
        outbox.writeAll(rows)
    }

    /** What the suite put among its rows itself, where it stands there. */
    fun inject(rows: List<StoredCommand>, ids: Set<String>) {
        val known = rows().associate { it.command.commandId to it.state }
        if (rows.all { known[it.command.commandId] == String(it.state.toByteArray()) } || rows.size < ids.size) return
        rows().forEach { outbox.delete(it.command.commandId) }
        for (row in rows) outbox.writeAll(listOf(OutboxRow(with(row.command) { OutboxCommand(commandId, threadId, messageId, payload) }, row.state)))
    }

    fun keys() = outbox.keys()

    fun read(commandId: String) = outbox.read(commandId)

    fun delete(commandId: String) {
        Disks.writes++
        outbox.delete(commandId)
    }

    companion object { const val ENV = "env-1" }
}

private class DiskOutbox(private val ports: OutboxPorts, private val disk: Disk) : OutboxUnderTest {
    /** The suite decides where it crashes; the file has what the suite's own rows have at that moment. */
    private inner class Tee : dev.terncode.sync.outbox.OutboxStore {
        override fun writeAll(rows: List<OutboxRow>) {
            val stored = rows.map { StoredCommand(Disks.out(it.command), it.state) }
            try {
                ports.store.writeAll(stored)
            } catch (crash: SimulatedCrash) {
                if (stored.all { row -> runCatching { ports.store.read(row.command.commandId) }.getOrNull() == row }) disk.write(rows)
                throw crash
            }
            disk.write(rows)
        }

        override fun delete(commandId: String) {
            try {
                ports.store.delete(commandId)
            } catch (crash: SimulatedCrash) {
                if (ports.store.keys().none { it.commandId == commandId }) disk.delete(commandId)
                throw crash
            }
            disk.delete(commandId)
        }

        override fun readAll() = disk.rows()

        override fun keys(): List<OutboxKey> = disk.keys()

        /** Which rows cannot be read is the suite's affair; what is in the others is the file's. */
        override fun read(commandId: String): OutboxRow? {
            ports.store.read(commandId)
            return disk.read(commandId)
        }
    }

    private val outbox = Outbox(
        dev.terncode.sync.outbox.OutboxPorts(
            object : dev.terncode.sync.outbox.OutboxTransport {
                override fun send(command: OutboxCommand) = ports.transport.send(Disks.out(command))

                override fun wantsThread(threadId: String) = ports.transport.wantsLookUp(threadId)

                override fun replyOverdue(commandId: String) = ports.transport.replyOverdue(commandId)
            },
            Tee(),
            ports.clock::nowMillis,
            ports.ids::next,
            ports.listener::changed,
            serverMillis = ports.clock::serverMillis,
        ),
    )

    private fun new(wanted: Wanted) = when (wanted) {
        is SendMessage -> NewCommand(wanted.threadId, Effect.Message) { _, _ -> wanted.text }
        is AnswerRequest -> NewCommand(wanted.threadId, Effect.Request(wanted.requestId)) { _, _ -> "${wanted.requestId} ${wanted.decision}" }
        is StopRun -> NewCommand(wanted.threadId, Effect.Receipt) { _, _ -> "stop ${wanted.runId}" }
        is CreateThread -> NewCommand(wanted.threadId, Effect.Create) { _, _ -> "create ${wanted.title}" }
    }

    override fun submit(intent: Intent): String = outbox.submit(new(intent))

    override fun stop(stop: StopRun): String = outbox.submit(new(stop))

    override fun create(create: CreateThread): String = outbox.submit(new(create))

    override fun retry(commandId: String) = outbox.retry(commandId)

    override fun sendAgain(commandId: String) = outbox.sendAgain(commandId)

    override fun lookUpFailed(threadId: String) = outbox.lookUpFailed(threadId)

    override fun refusal(commandId: String) = outbox.refusal(commandId)

    override fun discard(commandId: String) = outbox.discard(commandId)

    override fun gone(threadId: String) = outbox.gone(threadId)

    override fun cannotLookUp(threadId: String) = outbox.cannotLookUp(threadId)

    override fun list(threadId: String) = outbox.list(threadId).map { ShownCommand(it.command.commandId, Status.valueOf(it.status.name), it.command.payload) }

    override fun connected() = outbox.connected()

    override fun disconnected() = outbox.disconnected()

    override fun synchronized(threadId: String, facts: ThreadFacts) = outbox.synchronized(threadId, Facts(facts))

    override fun observed(threadId: String, facts: ThreadFacts) = outbox.observed(threadId, Facts(facts))

    override fun reply(commandId: String, reply: Reply) = outbox.reply(
        commandId,
        when (reply) {
            is Reply.Accepted -> OutboxReply.Accepted(reply.sequence)
            is Reply.Refused -> OutboxReply.Refused(reply.message, RefusalKind.valueOf(reply.kind.name))
        },
    )

    override fun tick() = outbox.tick()

    override fun status(commandId: String) = outbox.status(commandId)?.let { Status.valueOf(it.name) }

    override fun commands() = outbox.commands()

    private class Facts(private val facts: ThreadFacts) : dev.terncode.sync.outbox.ThreadFacts {
        override val sequence get() = 0L

        override fun hasMessage(messageId: String) = messageId in facts.messageIds

        override fun isPending(requestId: String) = requestId in facts.pendingRequestIds

        override fun showsAllSince(serverMillis: Long?) = facts.isComplete || (serverMillis != null && facts.oldestAt?.let { it < serverMillis } == true)
    }
}
