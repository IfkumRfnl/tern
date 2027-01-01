package dev.terncode.net.live

import dev.terncode.net.Commands
import dev.terncode.protocol.model.RunStatus
import dev.terncode.sync.SessionState
import dev.terncode.sync.outbox.OutboxStatus
import java.io.File
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.condition.EnabledIfSystemProperty
import org.junit.jupiter.api.io.TempDir

/** Messages on a connection that is cut at random points: the server must hold each of them exactly once. */
@EnabledIfSystemProperty(named = "tern.sandbox", matches = "true")
class LiveCutTest {
    @TempDir
    lateinit var directory: Path

    private fun note(text: String) {
        println("TC_EVIDENCE $text")
        File("build/live.txt").apply { parentFile.mkdirs() }.appendText(text + "\n")
    }

    /** Where it was cut. */
    private enum class Cut { InTheCommand, InTheAnswer, SoonAfter, BeforeSend, AndWhileReconnecting, BlackHole }

    private val ended = setOf(RunStatus.Completed, RunStatus.Failed, RunStatus.Interrupted, RunStatus.Cancelled)

    private fun JsonObject.list(key: String) = (this[key] as JsonArray).map { it.jsonObject }

    private fun JsonObject.string(key: String) = (this[key] as? JsonPrimitive)?.content.orEmpty()

    /** How often [marker] is there as a message of the user, and how many runs answer it. */
    private fun JsonObject.count(marker: String): Pair<Int, Int> {
        val messages = list("messages").filter { it.string("role") == "user" && marker in it.string("text") }
        val ids = messages.map { it.string("id") }
        return messages.size to list("runs").count { it.string("userMessageId") in ids }
    }

    /** Whatever state the connection is in, it is wanted now: the waits between attempts are not what this is about. */
    private fun LiveClient.settle(command: String) {
        val end = System.currentTimeMillis() + 60_000
        while (true) {
            val (status, state) = on { session.sync.status(command) to session.status.state }
            if (status == null || status == OutboxStatus.NotDelivered || status == OutboxStatus.Rejected) return
            if (state == SessionState.Backoff || state == SessionState.Blocked) on { session.retryNow() }
            check(System.currentTimeMillis() < end) { "$command is $status, session ${session.status} ${told.takeLast(10)}" }
            Thread.sleep(5)
        }
    }

    private fun cut(kind: Cut, proxy: CuttingProxy, client: LiveClient, random: Random, send: () -> String): String = when (kind) {
        Cut.InTheCommand -> {
            proxy.cutAfter(bytesToServer = random.nextLong(0, 700))
            send()
        }
        Cut.InTheAnswer -> {
            proxy.cutAfter(bytesToClient = random.nextLong(0, 3_000))
            send()
        }
        Cut.SoonAfter -> send().also {
            Thread.sleep(random.nextLong(0, 40))
            proxy.cut()
        }
        Cut.BeforeSend -> {
            proxy.cut()
            send()
        }
        Cut.AndWhileReconnecting -> send().also {
            proxy.cut()
            repeat(3) {
                client.on { client.session.retryNow() }
                Thread.sleep(random.nextLong(0, 60))
                proxy.cut()
            }
        }
        Cut.BlackHole -> {
            proxy.isBlackHole = true
            send().also {
                client.on { client.session.networkChanged() }
                client.until("the silence is noticed", 10_000) { client.session.status.state != SessionState.Ready }
                proxy.isBlackHole = false
            }
        }
    }

    @Test
    @Timeout(900)
    fun `a socket that is cut 200 times loses no message and doubles none`() {
        val random = Random(System.getProperty("tern.cut.seed")?.toInt() ?: 103)
        val proxy = CuttingProxy(Sandbox.PORT)
        val kinds = HashMap<Cut, Int>()
        val statuses = HashMap<OutboxStatus, Int>()
        val resent = java.util.TreeMap<Int, Int>()
        LiveClient(directory.toFile(), proxy.port).apply { pair() }.use { client ->
            client.begin()
            client.live()
            val threads = List(4) { client.newThread("T-0103 cuts $it") }
            val shown = threads.map { client.Shown(it).live() }
            val sent = LinkedHashMap<String, Pair<String, String>>()
            for (n in 1..CUTS) {
                val at = n % threads.size
                client.until("the run before is over", 60_000) { shown[at].state.data?.records?.runs?.all { it.status in ended } == true && client.session.status.state == SessionState.Ready || kick(client) }
                val kind = if (n % 40 == 0) Cut.BlackHole else Cut.entries.filter { it != Cut.BlackHole }.random(random)
                kinds.merge(kind, 1, Int::plus)
                val command = cut(kind, proxy, client, random) { client.submit(Commands.message(threads[at], "Please go on. cut-$n. [tern:echo]", Sandbox.model)) }
                client.settle(command)
                proxy.disarm()
                statuses.merge(if (client.isConfirmed(command)) OutboxStatus.Confirmed else checkNotNull(client.status(command)), 1, Int::plus)
                resent.merge(client.sends[command] ?: 0, 1, Int::plus)
                sent["cut-$n."] = threads[at] to command
            }
            client.until("the last run is over", 60_000) { shown.all { s -> s.state.data?.records?.runs?.all { it.status in ended } == true } || kick(client) }
            val held = threads.associateWith { client.Witness().thread(it) }
            val wrong = sent.mapValues { (marker, of) -> held.getValue(of.first).count(marker) }.filterValues { it != 1 to 1 }
            note("$CUTS messages, cuts by kind $kinds, connections cut ${proxy.cuts.get()}; outcome $statuses; sends per message $resent; sockets ${client.told.count { it.state == SessionState.Opening }}")
            assertEquals(emptyMap<String, Any>(), wrong, "marker: (messages, runs)")
            assertEquals(CUTS, held.values.sumOf { it.list("messages").count { m -> m.string("role") == "user" } })
            assertEquals(mapOf(OutboxStatus.Confirmed to CUTS), statuses)
            assertTrue(client.user.outbox(client.environmentId).readAll().isEmpty())
            note("the server holds each of the $CUTS messages exactly once, with one run each")
            if (CUTS >= 80) history(shown[0], CUTS / threads.size)
        }
        proxy.close()
    }

    /** A thread of many turns has a window and pages. */
    private fun history(left: LiveClient.Shown, turns: Int) {
        val id = left.id
        left.close()
        LiveClient(File(directory.toFile(), "fresh").apply { mkdirs() }).apply { pair() }.use { fresh ->
            fresh.begin()
            fresh.live()
            val shown = fresh.Shown(id).live()
            val first = shown.state.data!!.rows.size
            assertTrue(shown.state.history.hasMoreHistory)
            var pages = 0
            while (shown.state.history.hasMoreHistory && pages < 60) {
                var over = false
                fresh.on { fresh.session.sync.openThread(id) { next, _ -> shown.state = next }.session.loadEarlier { over = true } }
                fresh.until("an older page") { over }
                pages++
            }
            val rows = shown.state.data!!.rows
            assertEquals(rows.size, rows.map { it.sourceItemId }.toSet().size)
            assertEquals(turns, rows.count { it.item is dev.terncode.protocol.model.UserMessageItem })
            note("a thread of $turns turns: $first rows at first, ${rows.size} after $pages older pages")
        }
    }

    private fun kick(client: LiveClient): Boolean {
        if (client.session.status.state == SessionState.Backoff) client.session.retryNow()
        return false
    }

    @Test
    @Timeout(600)
    fun `bursts on a connection that is cut are in order, at most once, and honest about it`() {
        val random = Random(7)
        val proxy = CuttingProxy(Sandbox.PORT)
        LiveClient(directory.toFile(), proxy.port).apply { pair() }.use { client ->
            client.begin()
            client.live()
            val thread = client.newThread("T-0103 bursts")
            val shown = client.Shown(thread).live()
            val commands = LinkedHashMap<String, String>()
            val ends = HashMap<String, OutboxStatus?>()
            repeat(15) { round ->
                client.until("ready", 60_000) { client.session.status.state == SessionState.Ready || kick(client) }
                repeat(3) { n ->
                    if (n == 1) proxy.cutAfter(bytesToServer = random.nextLong(0, 1_500), bytesToClient = random.nextLong(0, 4_000))
                    val marker = "burst-$round-$n."
                    commands[marker] = client.submit(Commands.message(thread, "Please go on. $marker [tern:echo]", Sandbox.model))
                    Thread.sleep(random.nextLong(0, 30))
                }
                // A confirmed command is forgotten: ask at once whether that is why it has no status.
                for (command in commands.values) if (command !in ends) { client.settle(command); ends[command] = if (client.isConfirmed(command)) OutboxStatus.Confirmed else client.status(command) }
                proxy.disarm()
            }
            client.until("all runs are over", 120_000) { shown.state.data?.records?.runs?.all { it.status in ended || it.status == RunStatus.RolledBack } == true || kick(client) }
            val held = client.Witness().thread(thread)
            val outcome = commands.mapValues { (marker, command) -> ends[command] to held.count(marker).first }
            note("bursts: ${outcome.values.groupingBy { it }.eachCount()}")
            for ((marker, what) in outcome) assertEquals(if (what.first == OutboxStatus.Confirmed) 1 else 0, what.second, "$marker is ${what.first}")
            val order = held.list("messages").filter { it.string("role") == "user" }.map { m -> commands.keys.single { it in m.string("text") } }
            assertEquals(commands.keys.filter { it in order }, order)
        }
        proxy.close()
    }

    @Test
    @Timeout(600)
    fun `a process that is killed while it sends`() {
        val random = Random(3)
        LiveClient(directory.toFile()).apply { pair() }.use { it.begin(); it.live(); for (n in 0..2) threads += it.newThread("T-0103 kills $n") }
        val submitted = ArrayList<String>()
        repeat(KILLS) { round ->
            val told = victim(round, random.nextLong(0, 600))
            submitted += told.filter { it.startsWith("submitted ") }.map { it.substringAfter(' ') }
            LiveClient(directory.toFile()).use { next ->
                next.begin()
                threads.forEach { next.Shown(it).live() }
                next.until("every message has an end", 60_000) { next.session.sync.commands().all { c -> next.session.sync.status(c) == OutboxStatus.Acked } || kick(next) }
            }
        }
        LiveClient(directory.toFile()).use { last ->
            last.begin()
            last.live()
            val shown = threads.map { last.Shown(it).live() }
            assertTrue(shown.all { s -> s.statuses.first { it.first != dev.terncode.sync.thread.ThreadStatus.Empty }.second > 0 }, "resumed from a cursor")
            last.until("all runs are over", 120_000) { shown.all { s -> s.state.data!!.records.runs.all { it.status in ended } } }
            last.until("nothing is left") { last.session.sync.commands().isEmpty() }
            val held = threads.map { last.Witness().thread(it) }
            val counts = submitted.associateWith { marker -> held.sumOf { it.count(marker).first } }
            note("$KILLS kills while sending: ${submitted.size} messages whose Send had returned, held once: ${counts.values.count { it == 1 }}, lost: ${counts.values.count { it == 0 }}, doubled: ${counts.values.count { it > 1 }}")
            assertEquals(emptyMap<String, Int>(), counts.filterValues { it != 1 })
            val all = held.flatMap { it.list("messages") }.filter { it.string("role") == "user" }.map { it.string("text") }
            assertEquals(all.size, all.toSet().size, "nothing twice, also of those whose Send had not returned")
        }
    }

    private val threads = ArrayList<String>()

    private fun victim(round: Int, killAfter: Long): List<String> {
        val process = ProcessBuilder(
            File(System.getProperty("java.home"), "bin/java").path, "-Xmx96m", "-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1", "-Dtern.root=${System.getProperty("tern.root")}",
            "-cp", System.getProperty("java.class.path"), "dev.terncode.net.live.LiveVictim", directory.toString(), round.toString(), threads.joinToString(","),
        ).redirectErrorStream(true).start()
        val told = java.util.Collections.synchronizedList(ArrayList<String>())
        val reading = Thread { runCatching { process.inputReader().forEachLine { told += it } } }.apply { start() }
        val end = System.currentTimeMillis() + 30_000
        while ("ready" !in told && process.isAlive && System.currentTimeMillis() < end) Thread.sleep(2)
        check("ready" in told) { "the victim did not start: ${told.takeLast(5)}" }
        Thread.sleep(killAfter)
        process.destroyForcibly()
        assertTrue(process.waitFor(30, TimeUnit.SECONDS))
        reading.join(5_000)
        return told.toList()
    }

    private companion object {
        val CUTS: Int = System.getProperty("tern.cuts")?.toInt() ?: 200
        const val KILLS = 12
    }
}

/** Sends as fast as it can until it is killed. */
object LiveVictim {
    @JvmStatic
    fun main(args: Array<String>) {
        val client = LiveClient(File(args[0])).begin()
        client.ready()
        val threads = args[2].split(',')
        threads.forEach { client.Shown(it) }
        println("ready")
        for (n in 1..1_000) {
            val marker = "kill-${args[1]}-$n."
            client.submit(Commands.message(threads[n % threads.size], "Please go on. $marker [tern:echo]", Sandbox.model))
            println("submitted $marker")
            System.out.flush()
            Thread.sleep(40)
        }
    }
}
