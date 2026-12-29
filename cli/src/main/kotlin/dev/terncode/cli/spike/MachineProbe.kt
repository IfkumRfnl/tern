package dev.terncode.cli.spike

import dev.terncode.cli.RpcFailure
import dev.terncode.cli.RpcSocket
import dev.terncode.cli.SocketClosed
import dev.terncode.cli.SocketOptions
import dev.terncode.cli.WireTap
import dev.terncode.cli.request
import dev.terncode.cli.shellSnapshot
import dev.terncode.connect.ConnectFailure
import dev.terncode.connect.ConnectHttp
import dev.terncode.connect.MachineClient
import dev.terncode.connect.Secret
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

/** Opens the machine's socket and keeps only numbers: no thread title, id or text leaves this file. */
class MachineProbe(private val http: ConnectHttp, private val machine: MachineClient, private val token: Secret) {

    /** Socket open, one ping, the inbox snapshot. Returns the number of threads in it. */
    fun liveInbox(entry: Entry): Int = socket { socket, pong ->
        val ping = System.nanoTime()
        socket.ping()
        withTimeout(5_000) { pong.await() }
        entry.ms("round trip", millis(ping))
        val shell = System.nanoTime()
        val threads = socket.shellSnapshot().getValue("threads").jsonArray.size
        entry.ms("inbox", millis(shell))
        entry.number("threads", threads.toLong())
        threads
    }.let { (threads, opened) -> entry.ms("socket open", opened); threads }

    /** Kinds and addresses the machine lists for direct use. Addresses are for the caller's eyes, not for a file. */
    fun directEndpoints(): List<Pair<String, String>> = socket { socket, _ ->
        val config = socket.request("server.getConfig", JsonObject(emptyMap())) as? JsonObject
        (config?.get("directEndpoints") as? JsonArray).orEmpty().map { it.jsonObject }.map { text(it, "kind") to text(it, "httpBaseUrl") }
    }.first

    private fun text(json: JsonObject, key: String) = (json[key] as? JsonPrimitive)?.content.orEmpty()

    private fun <T> socket(use: suspend (RpcSocket, CompletableDeferred<Unit>) -> T): Pair<T, Long> = runBlocking {
        val url = machine.socketUrl(token)
        val pong = CompletableDeferred<Unit>()
        val tap = WireTap { direction, text -> if (direction == '<' && "\"Pong\"" in text) pong.complete(Unit) }
        val started = System.nanoTime()
        val socket = RpcSocket(http.client, url, SocketOptions(pingEveryMs = 10_000), tap).open()
        try {
            withTimeout(15_000) { socket.opened.await() }
            val opened = millis(started)
            withTimeout(30_000) { use(socket, pong) } to opened
        } catch (e: SocketClosed) {
            throw ConnectFailure("socket", e.code.takeIf { it in 400..599 }, "socket_closed")
        } catch (_: RpcFailure) {
            throw ConnectFailure("socket", null, "rpc_failed")
        } catch (_: TimeoutCancellationException) {
            throw ConnectFailure("socket", null, "network_timeout")
        } finally {
            socket.close()
        }
    }

    private fun millis(since: Long) = (System.nanoTime() - since) / 1_000_000
}
