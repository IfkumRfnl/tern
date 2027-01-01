package dev.terncode.net.live

import dev.terncode.sync.SessionState
import dev.terncode.sync.shell.ShellStatus
import java.io.File
import java.net.URI
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.condition.EnabledIfSystemProperty
import org.junit.jupiter.api.io.TempDir

/**
 * How long it takes until the rows of a real server are live, over a slow line (tools/sandbox/line.mjs says what it does). Only with
 * -Dtern.line=<its three ports>, and the certificate of its TLS port in -Dtern.line.trust.
 */
@EnabledIfSystemProperty(named = "tern.line", matches = ".+")
class LiveStartBench {
    private val ports = System.getProperty("tern.line", "0,0,0").split(',')
    private val near = "http://127.0.0.1:${ports[0]}/"
    private val far = "https://localhost:${ports[1]}/"

    private fun line(order: String): List<String> = URI("http://127.0.0.1:${ports[2]}/?$order").toURL().readText().lines().filter(String::isNotEmpty)

    private fun LiveClient.isLive() = shell.status == ShellStatus.Live && session.status.state == SessionState.Ready

    /** Connections that were given up after they were open. */
    private var drops = 0

    private fun LiveClient.countDrops(from: Int) {
        drops += told.drop(from).zipWithNext().count { (a, b) -> a.state in setOf(SessionState.ConfigSync, SessionState.Ready) && b.state == SessionState.Backoff }
    }

    private fun wait(what: String, test: () -> Boolean) {
        val end = System.nanoTime() + 40_000_000_000
        while (!test()) {
            check(System.nanoTime() < end) { "never: $what" }
            Thread.sleep(1)
        }
    }

    private fun report(name: String, one: (Int) -> Long) {
        repeat(WARM) { one(-1 - it) }
        val asked = ArrayList<List<String>>()
        drops = 0
        val times = List(RUNS) { i ->
            line("count=1")
            one(i).also { asked += line("count=1") }
        }.sorted()
        val usual = asked.groupingBy { it.sorted() }.eachCount().maxBy { it.value }.key
        println("BENCH $name median=${(times[RUNS / 2 - 1] + times[RUNS / 2]) / 2} min=${times.first()} max=${times.last()} drops=$drops requests=${usual.size} signed=${usual.count { it.endsWith("signed") }} $usual")
    }

    @Test
    @Timeout(600)
    fun `time until the rows are live`(@TempDir directory: File) {
        System.setProperty("javax.net.ssl.trustStore", System.getProperty("tern.line.trust"))
        System.setProperty("javax.net.ssl.trustStorePassword", "changeit")
        line("near=160&far=160&gone=0")
        val paired = File(directory, "paired")
        LiveClient(paired.apply { mkdirs() }, ports[0].toInt()).apply { pair() }.die()
        fun start(of: File, addresses: List<String>): Long {
            val client = LiveClient(of, addresses = addresses)
            val from = System.nanoTime()
            client.begin()
            wait("live") { client.shell.status == ShellStatus.Live }
            return ((System.nanoTime() - from) / 1_000_000).also {
                client.ready()
                client.countDrops(0)
                client.close()
            }
        }
        if (System.getProperty("tern.line.only") != "again") for ((name, address) in listOf("http" to near, "https" to far)) {
            val kept = File(directory, "kept-$name").also { paired.copyRecursively(it) }
            start(kept, listOf(address))
            report("start with rows, $name") { start(kept, listOf(address)) }
        }
        if (System.getProperty("tern.line.only") != "again") report("first start, https") { n -> start(File(directory, "first-$n").also { paired.copyRecursively(it) }, listOf(far)) }

        /** The line of a client that is connected goes silent, and [what] happens. */
        fun again(addresses: List<String>, of: File, what: (LiveClient) -> Unit): Long {
            val client = LiveClient(of, addresses = addresses).begin()
            wait("live") { client.isLive() }
            // What is still on its way would pass for a sign of life.
            Thread.sleep(500)
            val told = client.told.size
            val trace = java.util.concurrent.CopyOnWriteArrayList<String>()
            val from = System.nanoTime()
            fun at() = (System.nanoTime() - from) / 1_000_000
            dev.terncode.net.NetTimes.sink = { trace += "${at()} $it" }
            what(client)
            wait("live again") { client.told.size > told && client.isLive() }
            return at().also {
                dev.terncode.net.NetTimes.sink = null
                client.countDrops(told + 1)
                if (it > SLOW) println("SLOW $it ${client.told.drop(told).map { s -> s.state }} $trace")
                client.close()
            }
        }
        fun moved(client: LiveClient) {
            client.engine.networkChanged()
            client.on { client.session.networkChanged() }
        }
        val kept = File(directory, "kept-https").also { if (!it.exists()) paired.copyRecursively(it) }
        report("back to the app, line dead, https") { again(listOf(far), kept) { line("dead=1"); it.kick() } }
        report("other network, line dead, https") { again(listOf(far), kept) { line("dead=1"); moved(it) } }
        line("near=6")
        report("out of the house: http nearby to https") {
            line("gone=0")
            again(listOf(near, far), kept) { line("dead=1&gone=1"); moved(it) }
        }
        line("gone=0")
    }

    private companion object {
        const val WARM = 2
        const val SLOW = 1_500L
        const val RUNS = 10
    }
}
