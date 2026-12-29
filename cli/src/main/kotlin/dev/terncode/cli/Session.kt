package dev.terncode.cli

import dev.terncode.protocol.frame.ServerFrame
import java.nio.file.Path
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** What every command needs: where the project is, the server, and where recordings go. */
class Context(val root: Path, base: String) {
    val environment = Environment(requireSandbox(base), root.resolve("sandbox/cli/state.json"))
    val fixtures: Path = root.resolve("fixtures")

    fun scrubber() = Scrubber(root, listOf(environment.bearer()))

    fun recorder(name: String) = Recorder(fixtures.resolve(name), scrubber())

    suspend fun connect(tap: WireTap = WireTap { _, _ -> }, options: SocketOptions = SocketOptions(), frameParts: Boolean = true): RpcSocket {
        val socket = RpcSocket(environment.http, environment.socketUrl(frameParts), options, tap).open()
        withTimeout(10_000) { socket.opened.await() }
        return socket
    }
}

class RpcFailure(val exit: ServerFrame.Exit) : RuntimeException("${exit.exitTag} ${exit.causeTags} ${exit.cause?.take(400)}")

suspend fun Call.await(ms: Long = 30_000): String? {
    val frame = withTimeout(ms) { exit.await() }
    if (frame.exitTag != "Success") throw RpcFailure(frame)
    return frame.value
}

suspend fun RpcSocket.request(tag: String, payload: JsonElement): JsonElement? =
    call(tag, payload).await()?.let(Json::parseToJsonElement)

suspend fun RpcSocket.dispatch(command: JsonObject): Long? =
    request(Payloads.DISPATCH, command)?.jsonObject?.get("sequence")?.jsonPrimitive?.longOrNull

fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

/** Follows one thread stream as plain JSON, only far enough to script a scenario. */
class ThreadFollower(private val socket: RpcSocket, threadId: String, after: Long? = null, flags: ThreadFlags = ThreadFlags()) {
    private class Waiter(val test: () -> Boolean, val done: CompletableDeferred<Unit> = CompletableDeferred())

    private val lock = Any()
    private val waiters = ArrayList<Waiter>()
    val runs = LinkedHashMap<String, String>()
    val requests = LinkedHashMap<String, Pair<String, String>>()
    val kinds = LinkedHashMap<String, Int>()
    var cursor = after ?: -1L; private set
    var live = false; private set
    val call = socket.call(Payloads.THREAD, Payloads.thread(threadId, after, flags), ::onItem)

    private fun onItem(text: String) {
        val item = Json.parseToJsonElement(text).jsonObject
        synchronized(lock) {
            val kind = item.text("kind").orEmpty()
            kinds.merge(kind, 1, Int::plus)
            when (kind) {
                "snapshot" -> onSnapshot(item)
                "event" -> onEvent(item)
                "synchronized" -> live = true
            }
            waiters.removeAll { waiter -> waiter.test().also { if (it) waiter.done.complete(Unit) } }
        }
    }

    private fun onSnapshot(item: JsonObject) {
        cursor = item.getValue("snapshotSequence").jsonPrimitive.content.toLong()
        val ids = item["ids"] as? JsonArray
        fun JsonObject.id() = this["id"]!!.jsonPrimitive.let { p -> if (p.isString) p.content else ids!![p.content.toInt()].jsonPrimitive.content }
        val projection = item.getValue("projection").jsonObject
        for (run in projection.getValue("runs") as JsonArray) runs[run.jsonObject.id()] = run.jsonObject.text("status").orEmpty()
        for (r in projection.getValue("runtimeRequests") as JsonArray) requests[r.jsonObject.id()] = r.jsonObject.text("kind").orEmpty() to r.jsonObject.text("status").orEmpty()
    }

    private fun onEvent(item: JsonObject) {
        cursor = item.getValue("sequence").jsonPrimitive.content.toLong()
        val event = item.getValue("event").jsonObject
        val payload = event["payload"] as? JsonObject ?: return
        val id = payload.text("id") ?: return
        when (event.text("type")) {
            "run.created", "run.updated" -> runs[id] = payload.text("status").orEmpty()
            "runtime-request.updated" -> requests[id] = payload.text("kind").orEmpty() to payload.text("status").orEmpty()
        }
    }

    suspend fun until(ms: Long = 90_000, test: ThreadFollower.() -> Boolean) {
        val waiter = Waiter({ test() })
        synchronized(lock) { if (test()) return else waiters.add(waiter) }
        withTimeout(ms) { waiter.done.await() }
    }

    suspend fun ended(count: Int) = until { runs.size >= count && runs.values.all { it in ENDED } }

    suspend fun pending(): Pair<String, String> {
        until { requests.values.any { it.second == "pending" } }
        return requests.entries.first { it.value.second == "pending" }.let { it.key to it.value.first }
    }

    fun close() = socket.interrupt(call)

    companion object {
        val ENDED = setOf("completed", "failed", "interrupted", "cancelled", "rolled_back")
    }
}

suspend fun RpcSocket.shellSnapshot(): JsonObject {
    val found = CompletableDeferred<JsonObject>()
    val call = call(Payloads.SHELL, Payloads.shell(omitIdle = false, omitSettled = false)) { text ->
        val item = Json.parseToJsonElement(text).jsonObject
        if (item.text("kind") == "snapshot") found.complete(item.getValue("snapshot").jsonObject)
    }
    return withTimeout(20_000) { found.await() }.also { interrupt(call) }
}
