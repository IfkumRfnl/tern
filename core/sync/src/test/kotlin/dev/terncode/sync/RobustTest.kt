package dev.terncode.sync

import dev.terncode.protocol.decode.direct.DecodeException
import dev.terncode.protocol.decode.direct.DirectDecoder
import dev.terncode.protocol.model.DynamicToolItem
import dev.terncode.protocol.model.ShellUnknown
import dev.terncode.sync.outbox.Effect
import dev.terncode.sync.outbox.NewCommand
import dev.terncode.sync.outbox.Outbox
import dev.terncode.sync.outbox.OutboxCommand
import dev.terncode.sync.outbox.OutboxPorts
import dev.terncode.sync.outbox.OutboxReply
import dev.terncode.sync.outbox.OutboxRow
import dev.terncode.sync.outbox.OutboxStatus
import dev.terncode.sync.outbox.OutboxTransport
import dev.terncode.sync.outbox.ThreadFacts
import dev.terncode.sync.shell.ShellIdentity
import dev.terncode.sync.shell.ShellInput
import dev.terncode.sync.shell.ShellSession
import java.util.concurrent.CountDownLatch
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout

/** What a broken peer, a full disk or an error of ours does to the parts around a thread. */
@Timeout(30)
class RobustTest {
    // Raw values

    private fun raw(input: String) = (DirectDecoder.turnItem(Synthetic.item(1, type = "dynamic_tool", extra = ""","input":$input""")) as DynamicToolItem).input

    @Test
    fun `a raw value is JSON or is refused`() {
        for (good in listOf("{}", "[]", " [ 1 , 2 ] ", "{\"a\":{\"b\":[true,false,null]}}", "-0.5e-7", "\"\\u00e9\\n\\\"\"", "[[],{},[{}]]", "{\"\":\"\"}", "0", "1E+2", "[".repeat(200) + "]".repeat(200))) {
            val found = checkNotNull(raw(good)) { good }
            assertEquals(good.trim(), found.text)
            found.parse()
        }
        assertNull(raw("null"))
        val bad = listOf(
            "[1,]", "[,1]", "{\"a\":1,}", "{a:1}", "{\"a\"}", "{\"a\" 1}", "[1", "{", "tru", "nulls", "01", "1.", ".5", "1e", "+1", "--1", "\"\\x\"", "\"\\u12G4\"", "\"a\nb\"", "'a'", "[1 2]",
            "{\"a\":1 \"b\":2}", "[}", "{]", "1-1", "\"\\u００41\"", "[".repeat(201) + "]".repeat(201),
        )
        for (text in bad) assertThrows(DecodeException::class.java, { raw(text) }, text)
    }

    // Shell rows

    private fun row(id: String, title: String = "T") = """{"id":"$id","projectId":"p","title":"$title","status":"idle","updatedAt":"2026-06-20T00:00:00.000Z"}"""

    private fun snapshot(sequence: Long, vararg rows: String) = """{"schemaVersion":2,"snapshotSequence":$sequence,"threads":[${rows.joinToString(",")}],"projects":[{"id":"p"},{"title":"no id"},7]}"""

    private val clock = FakeClock()
    private val transport = FakeTransport()
    private val http = FakeHttp()
    private val store = FakeStore()
    private val problems = ArrayList<String>()
    private val identity = ShellIdentity("1", null, omitIdleSubagents = true, omitOlderSettled = true)

    private fun shell(told: () -> Unit = {}) = ShellSession(SyncPorts(transport, http, store, clock, { what, _ -> problems += what })) { _, _ -> told() }.also { it.open() }

    private fun receive(vararg values: String) = transport.shellSinks.last().received(values.map(ShellInput::decode))

    @Test
    fun `an update that cannot be read is passed over, and the others go on`() {
        val s = shell()
        s.connected(identity)
        receive("""{"kind":"snapshot","snapshot":${snapshot(5, row("a"), "7", row("b").replace("\"T\"", "[]"), row("c"))}}""", Synthetic.SYNCHRONIZED)
        assertEquals(listOf("a", "c"), s.state.data!!.threads.map { it.id })
        assertEquals(listOf("p"), s.state.data!!.projects.map { it.id })
        receive("""{"kind":"thread.updated","sequence":6,"location":"active","thread":{"id":"a","title":[]}}""", """{"kind":"thread.updated","sequence":7,"location":"active","thread":${row("c", "New")}}""")
        assertEquals(1, s.unknownValues)
        assertEquals(7, s.cursor)
        assertEquals("New", s.state.data!!.threads[1].title)
        assertEquals(8L, (DirectDecoder.shellItem("""{"kind":"project.updated","sequence":8,"project":{"id":[]}}""") as ShellUnknown).sequence)
        assertThrows(DecodeException::class.java) { ShellInput.decode("""{"kind":"thread.updated","sequence":1.5,"location":"active","thread":${row("c")}}""") }
        assertEquals(null, (DirectDecoder.shellItem("""{"kind":"tern.future","sequence":"x"}""") as ShellUnknown).sequence)
    }

    @Test
    fun `rows that came over HTTP and never change are kept`() {
        http.shell = ShellLoad.Present(checkNotNull(DirectDecoder.shellSnapshot(snapshot(60, row("a")))))
        val s = shell()
        s.connected(identity)
        receive(Synthetic.SYNCHRONIZED)
        clock.advance(500)
        assertEquals(1, store.shellSaves)
        val early = FakeStore()
        val other = ShellSession(SyncPorts(transport, http, early, clock)) { _, _ -> }
        other.open()
        other.prepared(identity)
        other.connected(identity)
        clock.advance(500)
        assertEquals(1, early.shellSaves)
    }

    @Test
    fun `a server that never resumes is asked with growing pauses`() {
        val s = shell()
        s.connected(identity)
        receive("""{"kind":"snapshot-required"}""")
        assertEquals(2, transport.shellRequests.size, "at once the first time")
        repeat(5) { receive("""{"kind":"snapshot-required"}""") }
        assertEquals(2, transport.shellRequests.size)
        clock.advance(1_000)
        assertEquals(3, transport.shellRequests.size)
        receive("""{"kind":"snapshot","snapshot":${snapshot(5, row("a"))}}""", Synthetic.SYNCHRONIZED)
        receive("""{"kind":"snapshot-required"}""")
        assertEquals(4, transport.shellRequests.size, "it had been well")
        assertEquals(5, s.cursor)
    }

    @Test
    fun `a replay of the inbox that cannot be read is not asked for again from the same cursor`() {
        val s = shell()
        s.connected(identity)
        receive("""{"kind":"snapshot","snapshot":${snapshot(5, row("a"))}}""", Synthetic.SYNCHRONIZED)
        val asked = http.shellCalls.size
        transport.shellSinks.last().failed(StreamFailure.Defect)
        clock.advance(300)
        assertEquals(asked + 1, http.shellCalls.size)
        assertNull(http.shellCalls.last().resumeFrom)
        assertNull(transport.shellRequests.last().afterSequence)
        assertEquals(1, s.state.data!!.threads.size)
    }

    @Test
    fun `removals are remembered up to a number, then everything is read again`() {
        val s = shell()
        s.connected(identity)
        receive("""{"kind":"snapshot","snapshot":${snapshot(5, row("a"))}}""")
        val generation = s.state.generation
        for (n in 1..256) receive("""{"kind":"thread.removed","sequence":${5 + n},"location":"active","threadId":"x$n"}""")
        assertEquals(256, s.state.removedAt.size)
        assertEquals(generation, s.state.generation)
        receive("""{"kind":"thread.removed","sequence":400,"location":"active","threadId":"y"}""")
        assertTrue(s.state.removedAt.isEmpty())
        assertTrue(s.state.generation > generation)
    }

    @Test
    fun `an inbox that was closed tells and saves nothing`() {
        var told = 0
        val s = shell { told++ }
        s.connected(identity)
        receive("""{"kind":"snapshot","snapshot":${snapshot(5, row("a"))}}""")
        s.close()
        assertEquals(1, store.shellSaves)
        val before = listOf(told, store.shellSaves, transport.shellRequests.size, http.shellCalls.size)
        receive("""{"kind":"thread.updated","sequence":6,"location":"active","thread":${row("a", "New")}}""")
        s.connected(identity)
        s.connecting()
        s.prepared(identity)
        s.resubscribe()
        s.flush()
        clock.advance(60_000)
        assertEquals(before, listOf(told, store.shellSaves, transport.shellRequests.size, http.shellCalls.size))
    }

    @Test
    fun `an inbox listener or store that throws does not end the stream`() {
        val broken = object : FakeStore() {
            override fun saveShell(shell: dev.terncode.sync.shell.CachedShell, change: dev.terncode.sync.shell.ShellChange) = error("disk full")
        }
        val s = ShellSession(SyncPorts(transport, http, broken, clock, { what, _ -> problems += what })) { _, _ -> error("the screen fails") }
        s.open()
        s.connected(identity)
        receive("""{"kind":"snapshot","snapshot":${snapshot(5, row("a"))}}""", Synthetic.SYNCHRONIZED)
        clock.advance(20_000)
        receive("""{"kind":"thread.updated","sequence":6,"location":"active","thread":${row("a", "New")}}""")
        assertEquals(6, s.cursor)
        assertEquals(setOf("tell of the inbox", "save the inbox"), problems.toSet())
    }

    // Threads of ours

    private class Sink : StreamSink<Int> {
        val got = ArrayList<Int>()
        val failures = ArrayList<StreamFailure>()
        var throws = false

        override fun received(values: List<Int>) {
            got += values
            check(!throws) { "the sink fails" }
        }

        override fun failed(failure: StreamFailure) {
            failures += failure
        }
    }

    private fun endless(n: Int): Int = if (n < 0) n else 1 + endless(n + 1)

    @Test
    fun `whatever reading a value throws, the stream ends and does not hang`() {
        for (decode in listOf<(String) -> Int>({ endless(0) }, { throw LinkageError("a class is missing") }, { error("no") })) {
            val sink = Sink()
            val lane = DecodeLane({ runCatching { it.run() } }, { it.run() }, decode, sink)
            lane.received(listOf("1")) { }
            assertEquals(listOf<StreamFailure>(StreamFailure.Unreadable), sink.failures)
        }
    }

    @Test
    fun `a pool that has ended is a broken stream, a sync thread that has ended is nothing`() {
        val sink = Sink()
        DecodeLane({ throw RejectedExecutionException() }, { it.run() }, String::toInt, sink).received(listOf("1")) { }
        assertEquals(listOf<StreamFailure>(StreamFailure.Unreadable), sink.failures)
        DecodeLane({ it.run() }, { throw RejectedExecutionException() }, String::toInt, sink).received(listOf("1")) { }
        assertTrue(sink.got.isEmpty())
    }

    @Test
    fun `a sink that throws is acknowledged all the same, and a broken value behind it is still told`() {
        val sink = Sink().apply { throws = true }
        val applied = ArrayList<Int>()
        val later = ArrayList<Runnable>()
        val lane = DecodeLane({ it.run() }, { later += it }, String::toInt, sink)
        lane.received(listOf("1")) { applied += 1 }
        lane.received(listOf("x")) { applied += 2 }
        assertThrows(IllegalStateException::class.java) { later.single().run() }
        assertEquals(listOf(1), applied)
        assertEquals(listOf<StreamFailure>(StreamFailure.Unreadable), sink.failures)
    }

    @Test
    fun `what a task throws is told, and the next one runs`() {
        val told = java.util.concurrent.CopyOnWriteArrayList<String>()
        val thread = SyncThread({ Thread(it, "sync") }, problems = { _, e -> told += e.message!! })
        val done = CountDownLatch(1)
        thread.execute { error("one") }
        thread.after(1) { throw AssertionError("two") }
        thread.after(20) { done.countDown() }
        assertTrue(done.await(10, TimeUnit.SECONDS))
        assertEquals(listOf("one", "two"), told)
        thread.shutdown()
        thread.after(5) { error("never") }.cancel()
    }

    // Rows of the outbox

    private val rows = Rows()
    private var ids = 0
    private val sent = ArrayList<OutboxCommand>()

    private fun outbox() = Outbox(
        OutboxPorts(object : OutboxTransport { override fun send(command: OutboxCommand) { sent += command } }, rows, clock::nowMillis, { "$it-${++ids}" }),
    )

    private class Facts(private val messages: Set<String> = emptySet(), private val pending: Set<String> = emptySet()) : ThreadFacts {
        override val sequence get() = 0L

        override fun hasMessage(messageId: String) = messageId in messages

        override fun isPending(requestId: String) = requestId in pending

        override fun showsAllSince(serverMillis: Long?) = true
    }

    private fun Outbox.send(effect: Effect = Effect.Message) = submit(NewCommand("t", effect) { c, _ -> "text of $c" })

    @Test
    fun `a row comes back as it was, whatever is in its texts`() {
        val strange = "a\u001fb\u001f\u0000é🙂\n"
        val first = outbox()
        first.connected()
        first.synchronized("t", Facts(pending = setOf(strange)))
        val id = first.send(Effect.Request(strange))
        first.reply(id, OutboxReply.Refused("no, $strange"))
        val next = outbox()
        assertEquals(OutboxStatus.Rejected, next.status(id))
        assertEquals("no, $strange", next.refusal(id))
        rows.rows.clear()
        val asked = outbox().send(Effect.Request(strange))
        val again = outbox()
        again.synchronized("t", Facts(pending = setOf("a")))
        again.connected()
        assertEquals(OutboxStatus.AnsweredElsewhere, again.status(asked).takeIf { sent.none { it.commandId == asked } })
    }

    @Test
    fun `a text, an id or a state that was damaged is never acted on`() {
        val id = outbox().send()
        val row = rows.rows.getValue(id)
        val damaged = listOf(
            row.copy(command = row.command.copy(payload = row.command.payload + ".")), row.copy(command = row.command.copy(threadId = "u")),
            row.copy(command = row.command.copy(messageId = "m")), row.copy(command = row.command.copy(messageId = null)),
        ) + row.state.indices.map { at -> row.copy(state = row.state.replaceRange(at, at + 1, if (row.state[at] == '7') "8" else "7")) }.filter { it.state != row.state }
        for (bad in damaged) {
            rows.rows[id] = bad
            val outbox = outbox()
            assertEquals(OutboxStatus.Unreadable, outbox.status(id), bad.state)
            outbox.connected()
            assertTrue(sent.isEmpty())
        }
        rows.rows[id] = row
        outbox().connected()
        assertEquals(listOf(id), sent.map { it.commandId })
    }

    @Test
    fun `a message that was tapped keeps its new place after a restart`() {
        val first = outbox()
        val old = first.send()
        clock.now += 90_000_000
        val young = first.send()
        first.tick()
        first.retry(old)
        assertEquals(listOf(young, old), first.commands())
        val next = outbox()
        assertEquals(listOf(young, old), next.commands())
        assertEquals(listOf(young, old), next.list("t").map { it.command.commandId })
        val newest = next.send()
        next.connected()
        for (id in listOf(young, old, newest)) next.reply(id, OutboxReply.Accepted(1))
        assertEquals(listOf(young, old, newest), sent.map { it.commandId })
    }

    @Test
    fun `what was seen and could not be deleted is not there at the next start`() {
        val outbox = outbox()
        outbox.connected()
        outbox.synchronized("t", Facts())
        val id = outbox.send()
        var deletes = 0
        rows.onDelete = { if (deletes++ == 0) error("busy") }
        outbox.observed("t", Facts(messages = setOf(sent.single().messageId!!)))
        assertNull(outbox.status(id))
        assertTrue(outbox.isConfirmed(id))
        assertTrue(rows.rows.getValue(id).state.contains("Confirmed"))
        val next = outbox()
        assertTrue(next.commands().isEmpty())
        assertTrue(rows.rows.isEmpty())
    }

    @Test
    fun `lists and confirmed ids are bounded and stay as they were handed out`() {
        val outbox = outbox()
        outbox.connected()
        val first = outbox.send(Effect.Receipt)
        val list = outbox.list("t")
        assertThrows(UnsupportedOperationException::class.java) { (list as MutableList<*>).clear() }
        outbox.reply(first, OutboxReply.Accepted(1))
        assertEquals(1, list.size)
        assertTrue(outbox.list("t").isEmpty())
        assertTrue(outbox.isConfirmed(first))
        repeat(300) { outbox.reply(outbox.send(Effect.Receipt), OutboxReply.Accepted(1)) }
        assertFalse(outbox.isConfirmed(first))
    }

    @Test
    fun `a row of the version before is shown and not acted on`() {
        rows.rows["c"] = OutboxRow(OutboxCommand("c", "t", "m", "text"), listOf("1", "Queued", 0, 0, "", 0, "m", "").joinToString("\u001f"))
        val outbox = outbox()
        outbox.connected()
        assertEquals(OutboxStatus.Unreadable, outbox.status("c"))
        assertTrue(sent.isEmpty())
    }
}
