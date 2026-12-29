package dev.terncode.cli

import dev.terncode.protocol.frame.ServerFrame
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicLong
import javax.net.SocketFactory
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Counts bytes read from the socket: what compression leaves on the wire. */
class CountingSocketFactory(private val read: AtomicLong) : SocketFactory() {
    private inner class Counted : Socket() {
        override fun getInputStream() = object : java.io.FilterInputStream(super.getInputStream()) {
            override fun read(): Int = super.read().also { if (it >= 0) read.incrementAndGet() }
            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) read.addAndGet(it.toLong()) }
        }
    }

    override fun createSocket(): Socket = Counted()
    override fun createSocket(host: String?, port: Int): Socket = throw UnsupportedOperationException()
    override fun createSocket(host: String?, port: Int, local: InetAddress?, localPort: Int): Socket = throw UnsupportedOperationException()
    override fun createSocket(host: InetAddress?, port: Int): Socket = throw UnsupportedOperationException()
    override fun createSocket(a: InetAddress?, p: Int, l: InetAddress?, lp: Int): Socket = throw UnsupportedOperationException()
}

private fun Throwable.detail() = if (this is SocketClosed) "$message $detail" else message

/** Experiments behind docs/spikes/S1.md. Each writes fixtures/frames/<name>.jsonl. */
object ProbeCommand : Command {
    override val name = "probe"
    override val usage = "<exits|acks|noack|window|ping|silence|deflate|flags|shellflags|duplicate|protocol|parts|all> [--thread id]"

    private class Probe(val context: Context, val rec: Recorder, val threadId: String) {
        fun put(what: String, vararg values: Pair<String, Any?>) {
            val extra = values.associate { (k, v) -> k to toJson(v) }
            rec.note(what, extra)
            println("$what ${JsonObject(extra)}")
        }

        private fun toJson(v: Any?): JsonElement = when (v) {
            is JsonElement -> v
            is Number -> JsonPrimitive(v)
            is Boolean -> JsonPrimitive(v)
            else -> JsonPrimitive(v?.toString())
        }

        suspend fun outcome(what: String, call: Call, ms: Long = 15_000) {
            val exit = withTimeoutOrNull(ms) { runCatching { call.exit.await() } }
            val frame = exit?.getOrNull()
            put(what, "requestId" to call.id, "exit" to frame?.exitTag, "causeTags" to frame?.causeTags, "detail" to (exit?.exceptionOrNull()?.detail() ?: if (exit == null) "no exit in $ms ms" else null))
        }
    }

    private val probes: Map<String, suspend Probe.() -> Unit> = linkedMapOf(
        "exits" to { exits() }, "acks" to { acks() }, "noack" to { noAck() }, "window" to { window() }, "ping" to { ping() }, "silence" to { silence() },
        "deflate" to { deflate() }, "flags" to { flags() }, "shellflags" to { shellFlags() }, "duplicate" to { duplicate() },
        "protocol" to { protocol() }, "parts" to { parts() },
    )

    override suspend fun run(context: Context, args: Args): Int {
        val names = if (args.at(0, "probe") == "all") probes.keys else args.positional
        val threadId = args.option("thread") ?: longest(context)
        for (name in names) {
            val body = probes[name] ?: throw UsageException("unknown probe $name")
            context.recorder("frames/$name.jsonl").use { recorder ->
                try { Probe(context, recorder, threadId).body() } catch (e: Exception) { recorder.note("failed: ${e.message}"); println("$name FAILED ${e.message}") }
            }
        }
        return 0
    }

    private suspend fun longest(context: Context): String {
        val socket = context.connect()
        val shell = socket.shellSnapshot()
        socket.close()
        val threads = (shell.getValue("threads") as JsonArray).map { it.jsonObject }
        return checkNotNull((threads.firstOrNull { it.text("title") == "Many items" } ?: threads.first()).text("id"))
    }

    private suspend fun Probe.exits() {
        val s = context.connect(rec.tap(0))
        outcome("success", s.call("orchestration.getThreadTitles", buildJsonObject { put("threadIds", JsonArray(listOf(JsonPrimitive(threadId)))) }))
        outcome("typed failure: unknown thread", s.call("orchestration.getThreadProjection", buildJsonObject { put("threadId", "thread-does-not-exist") }))
        outcome("typed failure: refused command", s.call(Payloads.DISPATCH, Payloads.interrupt("thread-does-not-exist", "run-x")))
        outcome("bad payload", s.call("orchestration.getThreadProjection", buildJsonObject { put("nope", 1) }))
        outcome("unknown command type", s.call(Payloads.DISPATCH, buildJsonObject { put("type", "tern.unknown"); put("commandId", newId("cmd")) }))
        val stream = s.call(Payloads.THREAD, Payloads.thread(threadId))
        delay(1500)
        s.interrupt(stream)
        outcome("stream interrupted by client", stream)
        outcome("unknown thread stream", s.call(Payloads.THREAD, Payloads.thread("thread-does-not-exist")))
        outcome("unknown tag", s.call("tern.unknownMethod", buildJsonObject {}))
        outcome("request after the unknown tag", s.call("orchestration.getThreadTitles", buildJsonObject { put("threadIds", JsonArray(emptyList())) }))
        s.raw("""{"_tag":"Nonsense"}""")
        delay(800)
        s.raw("this is not json")
        delay(800)
        put("after bad frames", "closed" to s.closed.isCompleted, "defects" to s.defects, "detail" to (if (s.closed.isCompleted) s.closed.await().detail() else null))
        s.close()
    }

    /** Streams a run with acks on, then with one late ack. */
    private suspend fun Probe.acks() {
        val s = context.connect(rec.tap(0))
        val call = s.call(Payloads.THREAD, Payloads.thread(threadId))
        delay(2000)
        put("acked per chunk", "chunks" to call.chunks.get())
        s.close()
    }

    /** No acks: which chunks arrive, what a late ack releases, and what else still works on the socket. */
    private suspend fun Probe.noAck() {
        val s = context.connect(rec.tap(0), SocketOptions(autoAck = false))
        val target = newId("thread")
        val writer = context.connect()
        val project = (writer.shellSnapshot().getValue("projects") as JsonArray).first().jsonObject.text("id")!!
        writer.dispatch(Payloads.createThread(target, project, "Acks withheld"))
        val call = s.call(Payloads.THREAD, Payloads.thread(target))
        delay(1000)
        put("idle thread subscribed, nothing acked", "chunks" to call.chunks.get())
        val watcher = ThreadFollower(writer, target)
        writer.dispatch(Payloads.send(target, "[tern:stream bytes=1200 delay=40]"))
        watcher.ended(1)
        delay(1500)
        put("run finished, nothing acked", "chunks" to call.chunks.get(), "otherSocketKinds" to watcher.kinds.toString())
        val other = s.call("orchestration.getThreadTitles", buildJsonObject { put("threadIds", JsonArray(emptyList())) })
        outcome("another request on the same socket", other)
        for (i in 1..6) {
            s.ack(call)
            delay(700)
            put("after late ack $i", "chunks" to call.chunks.get())
        }
        delay(20_000)
        put("20 s later", "chunks" to call.chunks.get(), "closed" to s.closed.isCompleted)
        s.close()
        writer.close()
    }

    /** How many chunks the server sends ahead of acks, on a run long enough to exceed any window. */
    private suspend fun Probe.window() {
        val s = context.connect(options = SocketOptions(autoAck = false))
        val writer = context.connect()
        val target = newId("thread")
        val project = (writer.shellSnapshot().getValue("projects") as JsonArray).first().jsonObject.text("id")!!
        writer.dispatch(Payloads.createThread(target, project, "Ack window"))
        var values = 0
        val call = s.call(Payloads.THREAD, Payloads.thread(target)) { values++ }
        val watcher = ThreadFollower(writer, target)
        writer.dispatch(Payloads.send(target, "[tern:many count=60 delay=20]"))
        watcher.ended(1)
        delay(1500)
        put("long run ended, nothing acked", "chunks" to call.chunks.get(), "values" to values, "valuesOnAckedSocket" to watcher.kinds.values.sum())
        s.ack(call)
        delay(500)
        put("one ack", "chunks" to call.chunks.get(), "values" to values)
        repeat(call.chunks.get() - 1) { s.ack(call) }
        delay(500)
        // Now nothing is outstanding. While a second run streams, ack a fixed number at known times.
        val base = call.chunks.get()
        val seen = { watcher.kinds["event"] ?: 0 }
        writer.dispatch(Payloads.send(target, "[tern:many count=400 delay=30]"))
        delay(5000)
        put("second run, no acks yet", "newChunks" to call.chunks.get() - base, "eventsOnAckedSocket" to seen())
        for (acks in listOf(0, 1, 2, 3)) {
            val before = call.chunks.get()
            repeat(acks) { s.ack(call) }
            delay(2500)
            put("second run, $acks acks at once", "chunksReleased" to call.chunks.get() - before, "eventsOnAckedSocket" to seen())
        }
        s.close()
        writer.close()
    }

    private suspend fun Probe.ping() {
        val s = context.connect(rec.tap(0), SocketOptions(pingEveryMs = 0))
        delay(200)
        val before = s.pongs
        s.ping()
        delay(500)
        put("one ping", "pongs" to s.pongs - before)
        s.close()
    }

    /** No client traffic at all for 65 s: when the server speaks and whether it hangs up. */
    private suspend fun Probe.silence() {
        val s = context.connect(rec.tap(0), SocketOptions(pingEveryMs = 0))
        delay(65_000)
        put("65 s without client frames", "pongs" to s.pongs, "closed" to s.closed.isCompleted)
        s.close()
    }

    private suspend fun Probe.deflate() {
        for (offer in listOf(true, false)) {
            val read = AtomicLong()
            val http = context.environment.http.newBuilder().socketFactory(CountingSocketFactory(read)).build()
            var payload = 0L
            val s = RpcSocket(http, context.environment.socketUrl(), SocketOptions(offerDeflate = offer)) { d, text -> if (d == '<') payload += utf8Size(text) }.open()
            val response = s.opened.await()
            val atOpen = read.get()
            ThreadFollower(s, threadId, flags = ThreadFlags()).until { live }
            delay(500)
            put("thread snapshot", "offered" to offer, "extension" to response.header("sec-websocket-extensions"), "payloadBytes" to payload, "wireBytes" to read.get() - atOpen)
            s.close()
        }
    }

    private suspend fun Probe.flags() {
        val all = ThreadFlags()
        val none = ThreadFlags(bounded = false, deferredWork = false, compactTurnItems = false, compactIds = false, dedupedBodies = false)
        val cases = linkedMapOf(
            "none" to none, "all (official client)" to all, "bounded only" to none.copy(bounded = true), "deduped only" to none.copy(dedupedBodies = true),
            "all but bounded" to all.copy(bounded = false), "all but deferredWork" to all.copy(deferredWork = false),
            "all but compactTurnItems" to all.copy(compactTurnItems = false), "all but compactIds" to all.copy(compactIds = false),
            "all but dedupedBodies" to all.copy(dedupedBodies = false), "no completion marker" to all.copy(completionMarker = false),
        )
        for ((label, flags) in cases) measure(label, Payloads.thread(threadId, flags = flags))
    }

    private suspend fun Probe.measure(label: String, payload: JsonObject, tag: String = Payloads.THREAD) {
        val s = context.connect()
        var bytes = 0
        var shape: JsonObject? = null
        var snapshots = 0
        val kinds = ArrayList<String>()
        val call = s.call(tag, payload) { text ->
            val item = Json.parseToJsonElement(text).jsonObject
            kinds.add(item.text("kind").orEmpty())
            if (item.text("kind") == "snapshot") {
                // The shell sends a second, metadata-only snapshot: the first one carries the rows.
                snapshots++
                bytes += utf8Size(text)
                val body = (item["projection"] ?: item["snapshot"])!!.jsonObject
                if (shape == null) shape = JsonObject(body.filterValues { it is JsonArray }.mapValues { JsonPrimitive((it.value as JsonArray).size) } + mapOf("keys" to JsonPrimitive(item.keys.toString())))
            }
        }
        delay(1200)
        s.interrupt(call)
        s.close()
        put(label, "snapshotBytes" to bytes, "snapshots" to snapshots, "kinds" to kinds.distinct().toString(), "shape" to shape)
    }

    private suspend fun Probe.shellFlags() {
        measure("shell, both omitted", Payloads.shell(), Payloads.SHELL)
        measure("shell, idle subagents kept", Payloads.shell(omitIdle = false), Payloads.SHELL)
        measure("shell, older settled kept", Payloads.shell(omitSettled = false), Payloads.SHELL)
        measure("shell, resume from 0", Payloads.shell(after = 0), Payloads.SHELL)
        measure("shell, resume from 0 with httpSnapshotFallback", Payloads.shell(after = 0, httpFallback = true), Payloads.SHELL)
        measure("shell, resume from the far future", Payloads.shell(after = 999_999_999, httpFallback = true), Payloads.SHELL)
        for (gzip in listOf(true, false)) {
            val body = context.environment.getText("/api/orchestration/shell", gzip)
            put("http shell", "gzip" to gzip, "bytes" to utf8Size(body.text), "encoding" to body.encoding, "wireBytes" to body.wireBytes)
        }
    }

    private suspend fun Probe.duplicate() {
        val s = context.connect(rec.tap(0))
        val target = newId("thread")
        val project = (s.shellSnapshot().getValue("projects") as JsonArray).first().jsonObject.text("id")!!
        s.dispatch(Payloads.createThread(target, project, "Duplicate command"))
        val follower = ThreadFollower(s, target).also { it.until { live } }
        val command = Payloads.send(target, "[tern:echo]")
        val first = s.dispatch(command)
        follower.ended(1)
        val second = s.dispatch(command)
        delay(1500)
        put("same command twice", "first" to first, "second" to second, "runs" to follower.runs.size)
        val changed = JsonObject(command + ("text" to JsonPrimitive("[tern:echo seed=2]")))
        outcome("same commandId, other text", s.call(Payloads.DISPATCH, changed))
        val sameMessage = JsonObject(command + ("commandId" to JsonPrimitive(newId("cmd"))))
        outcome("new commandId, same messageId", s.call(Payloads.DISPATCH, sameMessage))
        delay(1500)
        put("afterwards", "runs" to follower.runs.size)
        s.close()
    }

    private suspend fun Probe.protocol() {
        for (version in listOf("1", "3", "")) {
            val s = RpcSocket(context.environment.http, context.environment.socketUrl(protocol = version), SocketOptions(), rec.tap(0)).open()
            val result = runCatching { s.opened.await() }
            put("protocol '$version'", "result" to (result.exceptionOrNull()?.detail() ?: "opened ${result.getOrNull()?.code}"))
            s.close()
        }
    }

    /** Raw messages of one large frame, heads and tails only, and the whole sizes. */
    private suspend fun Probe.parts() {
        for (frameParts in listOf(true, false)) {
            val sizes = ArrayList<JsonElement>()
            val s = context.connect({ d, text ->
                if (d == '<' && text.length > 1000) sizes.add(buildJsonObject {
                    put("bytes", utf8Size(text)); put("head", text.take(40)); put("tail", text.takeLast(20))
                })
            }, frameParts = frameParts)
            ThreadFollower(s, threadId).until { live }
            put("large frame", "frameParts" to frameParts, "messages" to JsonArray(sizes))
            s.close()
        }
    }
}
