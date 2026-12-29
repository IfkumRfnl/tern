package dev.terncode.testing

import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

/**
 * T3's own client as the core under test, through `tools/oracle/serve.mjs`. With it every suite must pass, which shows
 * that the suites ask for nothing T3 does not do. With a [fault] in front of it the suites must fail.
 * Only used with `-Ptern.oracle`.
 */
internal class OracleCore(private val fault: OracleFault? = null) : CoreUnderTest {
    private val id = next++

    override fun thread(threadId: String): StreamUnderTest = open(threadId)

    override fun shell(): StreamUnderTest = open(null)

    private fun open(threadId: String?): StreamUnderTest {
        val stream = OracleStream(id, threadId, request(id, "open") { put("thread", threadId) }.getValue("subscription").jsonPrimitive.long)
        return if (fault == null) stream else FaultyStream(stream, fault)
    }

    companion object {
        private var next = 0
        private val process: Process by lazy {
            val root = File(System.getProperty("tern.root"))
            val node = File(root, "tools/toolchain/node/node.exe")
            val builder = ProcessBuilder(node.path, File(root, "tools/oracle/serve.mjs").path).redirectError(ProcessBuilder.Redirect.INHERIT).directory(root)
            builder.environment().keys.removeIf { it.startsWith("T3CODE_") || it.startsWith("CLAUDE") }
            builder.start().also { Runtime.getRuntime().addShutdownHook(Thread { it.destroy() }) }
        }
        private val timer = Executors.newSingleThreadScheduledExecutor { work -> Thread(work).apply { isDaemon = true } }
        private val output: BufferedWriter by lazy { process.outputWriter(Charsets.UTF_8) }
        private val input: BufferedReader by lazy { process.inputReader(Charsets.UTF_8) }

        @Synchronized
        fun request(core: Int, op: String, body: JsonObjectBuilder.() -> Unit = {}): JsonObject {
            // A stuck oracle must fail the test, not hold the build queue: ending the process ends the blocked write or read.
            val watchdog = timer.schedule({ process.destroyForcibly() }, 60, TimeUnit.SECONDS)
            val line = buildJsonObject { put("core", core); put("op", op); body() }.toString()
            output.write(line)
            output.newLine()
            output.flush()
            val answer = try { read() } finally { watchdog.cancel(false) }
            answer["error"]?.let { throw IllegalStateException(it.jsonPrimitive.content) }
            return answer
        }

        private fun read() = Json.parseToJsonElement(requireNotNull(input.readLine()) { "the oracle ended" }).jsonObject
    }
}

private class OracleStream(private val core: Int, private val threadId: String?, private val subscription: Long) : StreamUnderTest, WorkPagesUnderTest {
    private fun ask(op: String, body: JsonObjectBuilder.() -> Unit = {}) =
        OracleCore.request(core, op) { put("thread", threadId); put("subscription", subscription); body() }

    override fun receive(value: String) { ask("receive") { put("value", value) } }

    override fun mergeHistoryPage(page: String) { ask("history") { put("page", page) } }

    override fun mergeWorkPage(anchorItemId: String, page: String) { ask("history") { put("page", page); put("anchor", JsonPrimitive(anchorItemId)) } }

    override fun cursor(): Long = ask("cursor").getValue("cursor").jsonPrimitive.long

    override fun view(): String = ask("view").getValue("view").toString()
}

/** One mistake each, the kind a port makes. */
internal enum class OracleFault { IgnoresLastValue, ShowsOldCursor, SwapsTwoRows, DropsTexts, SkipsUnknownSequence, ForgetsHistory }

private class FaultyStream(private val real: OracleStream, private val fault: OracleFault) : StreamUnderTest by real, WorkPagesUnderTest by real {
    private var count = 0
    private var cursorBefore = 0L

    override fun receive(value: String) {
        cursorBefore = real.cursor()
        if (fault == OracleFault.IgnoresLastValue && ++count % 25 == 0 && "synchronized" !in value.take(24)) return
        if (fault == OracleFault.SkipsUnknownSequence && UNKNOWN.any { it in value.take(400) }) return
        real.receive(value)
    }

    override fun mergeHistoryPage(page: String) { if (fault != OracleFault.ForgetsHistory) real.mergeHistoryPage(page) }

    override fun cursor(): Long = if (fault == OracleFault.ShowsOldCursor) cursorBefore else real.cursor()

    override fun view(): String = when (fault) {
        OracleFault.DropsTexts -> real.view().replace(TEXT, "\"text\":\"\"")
        OracleFault.SwapsTwoRows -> real.view().replace("\"visibility\":\"local\"", "\"visibility\":\"inherited\"")
        else -> real.view()
    }

    private companion object {
        val UNKNOWN = listOf("thread.levitated", "cosmic.ray", "telepathy")
        val TEXT = Regex("\"text\":\"(?:[^\"\\\\]|\\\\.)*\"")
    }
}
