package dev.terncode.cli

import dev.terncode.protocol.frame.FrameJoiner
import java.net.InetAddress
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Removes what must not reach a fixture: credentials, this PC's name and its paths. Sizes are taken before scrubbing. */
class Scrubber(root: Path, private val secrets: List<String>) {
    private val paths: List<Pair<String, String>> = run {
        val home = System.getProperty("user.home")
        // The sandbox lies in the main checkout, also when this is another one: its `.git` is a file that names it.
        val main = root.resolve(".git").takeIf { Files.isRegularFile(it) }?.let { Path.of(Files.readString(it).substringAfter("gitdir:").trim()).resolve("../../..").normalize() }
        listOfNotNull(root.toString() to "C:\\tern", main?.let { it.toString() to "C:\\tern" }, home to "C:\\home").flatMap { (from, to) ->
            // Plain, forward slashes, and JSON-escaped once and twice (JSON inside a JSON string).
            listOf(from to to, from.replace('\\', '/') to to.replace('\\', '/'), esc(from) to esc(to), esc(esc(from)) to esc(esc(to)))
        }.sortedByDescending { it.first.length }
    }
    private val machine = Regex(Regex.escape(InetAddress.getLocalHost().hostName), RegexOption.IGNORE_CASE)
    private val tokens = listOf(
        Regex("""("username":")[^"]+""") to "$1sandbox",
        Regex("""("(?:access_token|ticket|credential|wsTicket|token|authorization)":")[^"]+""") to "$1scrubbed",
        Regex("""(wsTicket=)[^&"\s]+""") to "$1scrubbed",
    )

    fun clean(text: String): String {
        var out = text
        for (s in secrets) if (s.isNotEmpty()) out = out.replace(s, "scrubbed")
        for ((from, to) in paths) out = out.replace(from, to, ignoreCase = true)
        out = out.replace(machine, "SANDBOX-PC")
        for ((regex, to) in tokens) out = out.replace(regex, to)
        return out
    }

    private fun esc(s: String) = s.replace("\\", "\\\\")
}

/**
 * Writes one session as JSON lines: `{t, s, dir, bytes, parts?, text}`. `t` is milliseconds since the start,
 * `s` the socket number, `bytes` the UTF-8 size on the wire before compression, `parts` the sizes of the frame's
 * parts when it was split, `text` the whole scrubbed frame. Notes and HTTP bodies are lines with their own keys.
 */
class Recorder(private val file: Path, private val scrubber: Scrubber) : AutoCloseable {
    private val start = System.nanoTime()
    private val writer = Files.newBufferedWriter(file.also { Files.createDirectories(it.parent) })

    fun tap(socket: Int): WireTap {
        val joiner = FrameJoiner()
        val parts = ArrayList<Int>()
        return WireTap { direction, text ->
            val bytes = utf8Size(text)
            if (direction == '>') return@WireTap frame(socket, direction, bytes, null, text)
            parts.add(bytes)
            val whole = joiner.accept(text) ?: return@WireTap
            frame(socket, direction, parts.sum(), parts.takeIf { it.size > 1 }, whole)
            parts.clear()
        }
    }

    private fun frame(socket: Int, direction: Char, bytes: Int, parts: List<Int>?, text: String) = line(buildJsonObject {
        put("t", elapsed()); put("s", socket); put("dir", direction.toString()); put("bytes", bytes)
        if (parts != null) put("parts", JsonArray(parts.map(::JsonPrimitive)))
        put("text", scrubber.clean(text))
    })

    fun note(text: String, extra: Map<String, JsonElement> = emptyMap()) = line(JsonObject(mapOf("t" to JsonPrimitive(elapsed()), "note" to JsonPrimitive(text)) + extra))

    fun http(path: String, body: HttpBody) = line(buildJsonObject {
        put("t", elapsed()); put("http", path); put("status", body.status); put("bytes", utf8Size(body.text))
        put("encoding", body.encoding); put("wireBytes", body.wireBytes); put("text", scrubber.clean(body.text))
    })

    private fun elapsed() = (System.nanoTime() - start) / 1_000_000

    @Synchronized
    private fun line(value: JsonObject) {
        writer.write(value.toString())
        writer.write("\n")
    }

    @Synchronized
    override fun close() = writer.close()
}

fun utf8Size(text: String): Int {
    var size = 0
    for (c in text) size += when {
        c.code < 0x80 -> 1
        c.code < 0x800 -> 2
        c.isSurrogate() -> 2
        else -> 3
    }
    return size
}
