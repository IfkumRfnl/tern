package dev.terncode.sync

import dev.terncode.protocol.decode.direct.DirectDecoder
import dev.terncode.sync.outbox.Effect
import dev.terncode.sync.outbox.NewCommand
import dev.terncode.sync.outbox.Outbox
import dev.terncode.sync.outbox.OutboxCommand
import dev.terncode.sync.outbox.OutboxPorts
import dev.terncode.sync.outbox.OutboxRow
import dev.terncode.sync.outbox.OutboxStore
import dev.terncode.sync.outbox.OutboxTransport
import dev.terncode.sync.outbox.ThreadFacts
import dev.terncode.sync.shell.ShellInput
import dev.terncode.sync.shell.ShellSession
import dev.terncode.sync.shell.ShellState
import dev.terncode.sync.thread.HistoryMerge
import dev.terncode.sync.thread.ThreadInput
import dev.terncode.sync.thread.ThreadReducer
import java.io.File
import java.lang.management.ManagementFactory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** What things cost on the JVM, written to build/sync-cost.txt. The phone decides about budgets; here the shape is checked. */
class CostTest {
    private val report = StringBuilder()

    private fun note(text: String) {
        println("TC_EVIDENCE $text")
        report.appendLine(text)
        File("build/sync-cost.txt").apply { parentFile.mkdirs() }.appendText(text + "\n")
    }

    private val thread = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean

    private class Reduced(val reducer: ThreadReducer, size: Int, textLength: Int) {
        private val text = "x".repeat(textLength)
        private var sequence = 1_000L
        private val last = size

        fun events(count: Int, at: Int = last): List<ThreadInput.Event> = List(count) {
            val item = it % 2 == 0
            val value = if (item) Synthetic.event(++sequence, "turn-item.updated", Synthetic.item(at, text)) else Synthetic.event(++sequence, "message.updated", Synthetic.message(at, text))
            ThreadInput.decode(value) as ThreadInput.Event
        }
    }

    private fun reduced(size: Int, textLength: Int = 200): Reduced {
        val snapshot = ThreadInput.decode(Synthetic.snapshot(items = size)) as ThreadInput.Snapshot
        return Reduced(ThreadReducer().also { it.install(snapshot.data) }, size, textLength)
    }

    /** Nanoseconds and bytes per event, the middle of many rounds. */
    private fun cost(of: Reduced, at: Int? = null): Pair<Double, Double> {
        val rounds = 60
        val perRound = 400
        val nanos = DoubleArray(rounds)
        val bytes = DoubleArray(rounds)
        for (round in 0 until rounds) {
            val events = if (at == null) of.events(perRound) else of.events(perRound, at)
            val allocated = thread.currentThreadAllocatedBytes
            val start = System.nanoTime()
            for (event in events) {
                of.reducer.apply(event.event, null)
                of.reducer.takeChanges()
            }
            nanos[round] = (System.nanoTime() - start).toDouble() / perRound
            bytes[round] = (thread.currentThreadAllocatedBytes - allocated).toDouble() / perRound
        }
        return nanos.sorted()[rounds / 2] to bytes.sorted()[rounds / 2]
    }

    @Test
    fun `an update to one streaming message costs the same at 100 and at 5000 items`() {
        repeat(2) { cost(reduced(100)); cost(reduced(5_000)) }
        val small = cost(reduced(100))
        val large = cost(reduced(5_000))
        val huge = cost(reduced(20_000))
        note("apply+take, last message: 100 items %.0f ns %.0f B, 5000 items %.0f ns %.0f B, 20000 items %.0f ns %.0f B".format(small.first, small.second, large.first, large.second, huge.first, huge.second))
        val longText = cost(reduced(5_000, 100_000))
        note("apply+take, last message of 100000 characters, 5000 items: %.0f ns %.0f B".format(longText.first, longText.second))
        val middle = cost(reduced(5_000), at = 2_500)
        note("apply+take, message 2500 of 5000: %.0f ns %.0f B".format(middle.first, middle.second))
        // Bytes do not depend on the load of the machine. The table of blocks is all that grows: 4 bytes per 64 items.
        assertTrue(large.second < small.second * 2) { "${small.second} B at 100 items, ${large.second} B at 5000" }
        assertTrue(large.first < small.first * 3 + 1_000) { "${small.first} ns at 100 items, ${large.first} ns at 5000" }
    }

    @Test
    fun `new rows at the end cost the same at 100 and at 5000 items`() {
        fun one(size: Int): Pair<Double, Double> {
            val of = reduced(size)
            val events = (1..2_000).map { ThreadInput.decode(Synthetic.event(5_000L + it, "turn-item.updated", Synthetic.item(size + it))) as ThreadInput.Event }
            val allocated = thread.currentThreadAllocatedBytes
            val start = System.nanoTime()
            for (event in events) { of.reducer.apply(event.event, null); of.reducer.takeChanges() }
            return (System.nanoTime() - start) / 2_000.0 to (thread.currentThreadAllocatedBytes - allocated) / 2_000.0
        }
        repeat(5) { one(100); one(5_000) }
        fun middle(size: Int) = List(9) { one(size) }.sortedBy { it.first }[4]
        val small = middle(100)
        val large = middle(5_000)
        note("append one row: 100 items %.0f ns %.0f B, 5000 items %.0f ns %.0f B".format(small.first, small.second, large.first, large.second))
        // Row, item and their two tables of blocks: 4 bytes per 64 items each.
        assertTrue(large.second < small.second * 2 + 300) { "${small.second} B at 100 items, ${large.second} B at 5000" }
        // A busy machine must not fail this; copying 5,000 places would be far above it.
        assertTrue(large.first < small.first * 5 + 8_000) { "${small.first} ns at 100 items, ${large.first} ns at 5000" }
    }

    @Test
    fun `opening, merging and the shell`() {
        val text = Synthetic.snapshot(items = 5_000)
        val page = """{"snapshotSequence":1,"items":[${(1..100).joinToString(",") { """{"position":0,"visibility":"local","sourceThreadId":"${Synthetic.THREAD}","sourceItemId":"item-$it","item":${Synthetic.item(it)}}""" }}],"nextCursor":null,"hasMoreHistory":false}"""
        val rest = (ThreadInput.decode(Synthetic.snapshot(items = 5_000)) as ThreadInput.Snapshot).data
        val shortened = rest.withTimeline(rows = dev.terncode.sync.list.Chunked.of(rest.rows.drop(100)), items = dev.terncode.sync.list.Chunked.of(rest.items.drop(100)))
        repeat(30) { ThreadInput.decode(text); HistoryMerge.merge(shortened, DirectDecoder.historyPage(page), null) }
        note("decode and restore 5000 items, ${text.length} characters: %.2f ms".format(median(21) { ThreadInput.decode(text) }))
        val read = DirectDecoder.historyPage(page)
        val merged = HistoryMerge.merge(shortened, read, null)
        assertEquals(5_000, merged.rows.size)
        note("merge a page of 100 rows into 4900: %.2f ms".format(median(21) { HistoryMerge.merge(shortened, read, null) }))
        shell()
    }

    private fun shell() {
        fun row(n: Int, title: String) = """{"id":"thread-$n","projectId":"p","title":"$title","status":"running","updatedAt":"2026-06-20T00:00:00.000Z","latestUserMessageAt":"2026-06-20T00:00:00.000Z","pad":"${"y".repeat(1_500)}"}"""
        val snapshot = """{"kind":"snapshot","snapshot":{"schemaVersion":2,"snapshotSequence":5,"threads":[${(1..1_000).joinToString(",") { row(it, "T$it") }}],"archivedThreads":[],"projects":[]}}"""
        note("decode a shell of 1000 threads, ${snapshot.length} characters: %.2f ms".format(median(21) { ShellInput.decode(snapshot) }))
        val transport = FakeTransport()
        var told: ShellState? = null
        val session = ShellSession(SyncPorts(transport, FakeHttp(), FakeStore(), FakeClock())) { state, _ -> told = state }
        session.open()
        session.connected(null)
        transport.shellSinks.last().received(listOf(ShellInput.decode(snapshot)))
        var sequence = 10L
        val cost = median(21) {
            val events = (1..200).map { ShellInput.decode("""{"kind":"thread.updated","sequence":${++sequence},"location":"active","thread":${row(it * 5, "N$sequence")}}""") }
            val start = System.nanoTime()
            transport.shellSinks.last().received(events)
            applied += System.nanoTime() - start
        }
        note("shell: decode and apply 200 rows of 1000: %.2f ms, of it apply %.3f ms".format(cost, applied.sorted()[applied.size / 2] / 1e6))
        assertEquals(1_000, told!!.data!!.threads.size)
    }

    private val applied = ArrayList<Long>()

    @Test
    fun `enqueueing a message`() {
        val all = LinkedHashMap<String, OutboxRow>()
        var id = 0
        val outbox = Outbox(
            OutboxPorts(
                object : OutboxTransport { override fun send(command: OutboxCommand) = Unit },
                object : OutboxStore {
                    override fun writeAll(rows: List<OutboxRow>) { for (row in rows) all[row.command.commandId] = row }
                    override fun delete(commandId: String) { all.remove(commandId) }
                    override fun readAll() = emptyList<OutboxRow>()
                },
                { 0L }, { "$it-${++id}" },
            ),
        )
        outbox.connected()
        var n = 0
        val whole = object : ThreadFacts {
            override val sequence get() = 0L
            override fun hasMessage(messageId: String) = false
            override fun isPending(requestId: String) = false
            override fun showsAllSince(serverMillis: Long?) = true
        }
        fun once(thread: String) {
            val command = outbox.submit(NewCommand(thread, Effect.Message) { c, m -> "$c$m" })
            outbox.reply(command, dev.terncode.sync.outbox.OutboxReply.Refused(""))
            outbox.synchronized(thread, whole)
            outbox.discard(command)
        }
        repeat(20_000) { once("thread-${n++ % 50}") }
        note("outbox: submit, send, reply, look-up, discard without the store's own cost: %.4f ms".format(median(201) { once("thread-1") }))
        assertTrue(all.isEmpty())
    }

    private fun median(rounds: Int, block: () -> Any?): Double =
        List(rounds) { val start = System.nanoTime(); block(); System.nanoTime() - start }.sorted()[rounds / 2] / 1e6
}
