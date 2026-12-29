package dev.terncode.net.live

import dev.terncode.connect.ConnectFailure
import dev.terncode.net.Commands
import dev.terncode.protocol.model.AssistantMessageItem
import dev.terncode.protocol.model.RequestStatus
import dev.terncode.protocol.model.RunStatus
import dev.terncode.sync.SessionState
import dev.terncode.sync.outbox.OutboxStatus
import dev.terncode.sync.shell.ShellStatus
import dev.terncode.sync.thread.ThreadStatus
import java.io.File
import java.nio.file.Path
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfSystemProperty
import org.junit.jupiter.api.io.TempDir

/** End to end against the isolated server, with the real store. */
@EnabledIfSystemProperty(named = "tern.sandbox", matches = "true")
class LiveTest {
    @TempDir
    lateinit var directory: Path

    private val clients = ArrayList<LiveClient>()

    private fun client(name: String = "a", port: Int = Sandbox.PORT, pair: Boolean = true): LiveClient =
        LiveClient(File(directory.toFile(), name).apply { mkdirs() }, port).also { if (pair) it.pair() }.begin().also { clients += it }

    private fun LiveClient.over() {
        clients -= this
        close()
    }

    @AfterEach
    fun close() = clients.toList().forEach { it.over() }

    private fun note(text: String) {
        println("TC_EVIDENCE $text")
        File("build/live.txt").apply { parentFile.mkdirs() }.appendText(text + "\n")
    }

    private fun millis(work: () -> Unit): Double = System.nanoTime().let { start -> work(); (System.nanoTime() - start) / 1e6 }

    @Test
    fun `pair, inbox, and again from the cache`() {
        lateinit var first: LiveClient
        val cold = millis {
            first = client()
            first.live()
        }
        val threads = first.shell.data!!.threads.size
        assertTrue(threads > 0)
        assertEquals(listOf(SessionState.Resolving, SessionState.Authorizing, SessionState.Opening, SessionState.ConfigSync, SessionState.Ready), first.told.map { it.state })
        first.over()
        lateinit var second: LiveClient
        val warm = millis {
            second = client(pair = false)
            second.live()
        }
        assertEquals(threads, second.shell.data!!.threads.size)
        assertEquals(first.shell.data!!.threads.map { it.id }.toSet(), second.shell.data!!.threads.map { it.id }.toSet())
        note("inbox of $threads threads: live %.0f ms after the first start, %.0f ms after a restart with a cache".format(cold, warm))
    }

    @Test
    fun `a code works once, and a wrong code is refused`() {
        val client = client()
        client.ready()
        val link = dev.terncode.connect.PairingLink.parse("http://127.0.0.1:${Sandbox.PORT}/pair#token=0000-0000")
        val failure = assertThrows(ConnectFailure::class.java) { dev.terncode.net.Pairing(client.engine, client.shelf, dev.terncode.connect.SoftwareProofKey.generate()).pair(link) }
        note("a wrong code: HTTP ${failure.status} ${failure.code} ${failure.reason}")
        assertTrue(failure.refused)
        assertNotNull(client.shelf.read(client.environmentId), "the pairing there was is not harmed")
    }

    @Test
    fun `the longest thread, its history and the work behind a row`() {
        val client = client()
        client.live()
        val longest = client.shell.data!!.threads.maxBy { it.itemCount }
        val shown = client.Shown(longest.id)
        val open = millis { shown.live() }
        val rows = shown.state.data!!.rows.size
        var pages = 0
        while (shown.state.history.hasMoreHistory && pages < 60) {
            var over = false
            client.on { client.session.sync.openThread(longest.id) { next, _ -> shown.state = next }.session.loadEarlier { over = true } }
            client.until("an older page") { over }
            pages++
        }
        val all = shown.state.data!!.rows
        assertEquals(all.size, all.map { it.sourceThreadId + it.sourceItemId }.toSet().size, "no row twice")
        note("longest thread: ${longest.itemCount} items, opened in %.0f ms with $rows rows, ${all.size} rows after $pages older pages".format(open))
        shown.close()
        client.over()
        val again = client(pair = false)
        val back = again.Shown(longest.id)
        back.live()
        assertTrue(back.statuses.any { it.first == ThreadStatus.Cached && it.second > 0 }, "shown from the cache first: ${back.statuses}")
    }

    @Test
    fun `stream, approve, ask`() {
        val client = client()
        client.live()
        val id = client.newThread("T-0103 tour")
        val shown = client.Shown(id).live()
        val sent = client.submit(Commands.message(id, "Please go on. [tern:stream bytes=2500 delay=20]", Sandbox.model))
        client.until("the message is confirmed") { client.session.sync.isConfirmed(sent) }
        client.until("the run is over") { shown.state.data!!.records.runs.let { r -> r.isNotEmpty() && r.all { it.status == RunStatus.Completed } } }
        assertTrue(shown.state.data!!.items.any { it is AssistantMessageItem && it.text.length > 1_000 })

        client.submit(Commands.message(id, "Please go on. [tern:approval]", Sandbox.model))
        client.until("an approval is asked for") { shown.state.data!!.records.requests.any { it.status == RequestStatus.Pending } }
        val approval = shown.state.data!!.records.requests.single { it.status == RequestStatus.Pending }
        val approved = client.submit(Commands.approval(id, approval.id, "accept"))
        client.until("it is approved") { client.session.sync.isConfirmed(approved) }
        client.until("the run is over") { shown.state.data!!.records.runs.all { it.status == RunStatus.Completed } }

        client.submit(Commands.message(id, "Please go on. [tern:question]", Sandbox.model))
        client.until("a question is asked") { shown.state.data!!.records.requests.any { it.status == RequestStatus.Pending } }
        val question = shown.state.data!!.records.requests.single { it.status == RequestStatus.Pending }
        val answered = client.submit(Commands.answers(id, question.id, mapOf("direction" to "North (Recommended)")))
        client.until("it is answered") { client.session.sync.isConfirmed(answered) }
        client.until("the run is over") { shown.state.data!!.records.runs.all { it.status == RunStatus.Completed } }
        assertTrue(client.user.outbox(client.environmentId).readAll().isEmpty(), "nothing is left to send")
        client.submit(Commands.interrupt(id, "run-that-is-not")).let { none ->
            // What T3 refuses while it plans is ambiguous on the wire; the identical command is told that it was rejected before.
            client.until("it is refused") { client.session.sync.status(none) == OutboxStatus.Rejected }
            note("an interrupt of a run that is not: ${client.status(none)} ${client.on { client.session.sync.refusal(none) }}")
        }
    }

    @Test
    fun `a large gap is closed, small and large, with what a fresh client sees`() {
        val reader = client("reader")
        reader.live()
        val writer = client("writer")
        writer.live()
        val id = reader.newThread("T-0103 gap")
        val shown = reader.Shown(id).live()
        for ((prompt, turns) in listOf("[tern:echo]" to 1, "[tern:many count=120]" to 3)) {
            val before = reader.on { reader.session.sync.openThread(id) { next, _ -> shown.state = next }.session.cursor }
            reader.on { reader.session.stop() }
            val there = writer.Shown(id).live()
            repeat(turns) {
                val runs = there.state.data!!.records.runs.size
                writer.submit(Commands.message(id, "Please go on. $prompt", Sandbox.model))
                writer.until("the run is over", 60_000) { there.state.data!!.records.runs.let { r -> r.size > runs && r.all { it.status == RunStatus.Completed } } }
            }
            Thread.sleep(500)
            reader.on { reader.session.start() }
            shown.live()
            reader.until("caught up") { shown.state.data!!.records.runs.size == there.state.data!!.records.runs.size }
            val fresh = client("fresh-$turns")
            fresh.live()
            val whole = fresh.Shown(id).live()
            assertEquals(whole.texts(), shown.texts(), "what a fresh client sees")
            assertEquals(fresh.Witness().thread(id).getValue("runs").let { (it as kotlinx.serialization.json.JsonArray).size }, shown.state.data!!.records.runs.size)
            note("gap of ${shown.state.sequence - before} sequences in the thread: caught up, ${shown.state.data!!.rows.size} rows against ${whole.state.data!!.rows.size} of a fresh client")
            there.close()
        }
        assertEquals(ShellStatus.Live, reader.shell.status)
    }
}
