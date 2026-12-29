package dev.terncode.protocol

import dev.terncode.protocol.decode.SealedUnionDecoder
import dev.terncode.protocol.decode.TypeFirstDecoder
import dev.terncode.protocol.decode.direct.DirectDecoder
import dev.terncode.protocol.decode.direct.Warmup
import dev.terncode.protocol.model.EventPayload
import dev.terncode.protocol.model.ThreadStreamItem
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.condition.EnabledIfSystemProperty

// The slow tier (tasks/README.md): runs only with `-Pslow`.
@EnabledIfSystemProperty(named = "tern.slow", matches = "true")
class WarmupTest {
    @Test
    fun `it uses every item type and every record`() {
        val snapshot = (DirectDecoder.threadItem(Warmup.snapshot()) as ThreadStreamItem.Snapshot).snapshot.projection
        assertEquals(TypeFirstDecoder.itemTypes.keys, Warmup.ITEMS.keys)
        assertEquals(Warmup.ITEMS.size, snapshot.turnItems.size)
        assertEquals(Warmup.ITEMS.size, snapshot.visibleTurnItems.size)
        val lists = with(snapshot) { listOf(runs, attempts, nodes, subagents, providerSessions, providerThreads, providerTurns, runtimeRequests, messages, checkpointScopes, checkpoints, contextTransfers) }
        assertTrue(lists.all { it.size == 1 })
        val payloads = Warmup.events().map { (DirectDecoder.threadItem(it) as ThreadStreamItem.Event).payload }
        assertTrue(payloads.none { it == EventPayload.Other || it == EventPayload.Activity })
        Warmup.run(2)
    }

    /** Each in its own process: the cost of the first decode is what the phone shows when a thread opens. */
    @Test
    @Timeout(180)
    fun `first decode in a fresh process`() {
        val fixture = Fixtures.file("threads/snapshot-1mib.json").path
        val lines = listOf("sealed", "typeFirst", "direct", "directWarm").map { mode ->
            val runs = List(3) { child(mode, fixture) }.map { out -> out.split(' ').map(String::toDouble) }
            fun range(at: Int) = "%.1f-%.1f".format(runs.minOf { it[at] }, runs.maxOf { it[at] })
            "$mode: first ${range(0)} ms, warm p50 ${range(1)} ms, warm-up ${range(2)} ms"
        }
        lines.forEach { println("TC_EVIDENCE first decode, 1 MiB, $it") }
        File("build/first-decode.txt").writeText(lines.joinToString("\n"))
    }

    private fun child(mode: String, fixture: String): String {
        val java = File(System.getProperty("java.home"), "bin/java").path
        val process = ProcessBuilder(java, "-Xmx256m", "-Xms64m", "-XX:+UseSerialGC", "-cp", System.getProperty("java.class.path"), "dev.terncode.protocol.FirstDecodeKt", mode, fixture).redirectErrorStream(true).start()
        val out = process.inputStream.bufferedReader().readText().trim()
        assertTrue(process.waitFor(40, TimeUnit.SECONDS) && process.exitValue() == 0) { out }
        return out
    }
}

object FirstDecode {
    fun run(mode: String, text: String): String {
        val decode: () -> Any = when (mode) {
            "sealed" -> ({ SealedUnionDecoder.decode(text) })
            "typeFirst" -> ({ TypeFirstDecoder.decode(text) })
            else -> ({ DirectDecoder.threadItem(text) })
        }
        val warmed = millis { if (mode == "directWarm") Warmup.run(1) }
        val first = millis { decode() }
        val all = List(300) { millis { decode() } }.drop(150).sorted()
        return "$first ${all[all.size / 2]} $warmed"
    }

    private inline fun millis(block: () -> Any): Double {
        val start = System.nanoTime()
        block()
        return (System.nanoTime() - start) / 1e6
    }
}
