package dev.terncode.protocol.frame

import dev.terncode.protocol.json.JsonScan
import dev.terncode.protocol.json.JsonScanException

/** A server frame, identified by a scan of its outer keys. Values stay as slices of the frame text. */
sealed interface ServerFrame {
    class Chunk(val requestId: String, val frame: String, val values: List<IntRange>) : ServerFrame {
        fun value(index: Int): String = frame.substring(values[index].first, values[index].last + 1)
    }

    /** [exitTag] is Success or Failure; [causeTags] are the `_tag` values of a failure's cause entries. */
    class Exit(
        val requestId: String,
        val exitTag: String,
        val value: String?,
        val cause: String?,
        val causeTags: List<String>,
    ) : ServerFrame

    /** Not tied to a request: a protocol-level defect, which ends every request of the socket. */
    class Defect(val text: String) : ServerFrame

    data object Pong : ServerFrame

    /** A tag this client does not know. */
    class Unknown(val tag: String?) : ServerFrame
}

object Envelope {
    /** One message of the socket: a frame, or an array of them, as a server sends those that waited for one another (T3 #69969). */
    inline fun read(message: String, each: (ServerFrame) -> Unit) {
        if (!message.startsWith('[')) return each(parse(message))
        var isEmpty = true
        JsonScan.forEachElement(message, 0) { start, _ ->
            isEmpty = false
            each(parse(message, start))
        }
        if (isEmpty) throw JsonScanException("no frame")
    }

    /** The frame that begins at [at]. */
    fun parse(frame: String, at: Int = 0): ServerFrame {
        var tag: String? = null
        var requestId = ""
        var values = -1
        var exit = -1
        JsonScan.forEachField(frame, at) { ks, ke, vs, ve ->
            when {
                JsonScan.regionEquals(frame, ks, ke, "_tag") -> tag = JsonScan.plainString(frame, vs, ve)
                JsonScan.regionEquals(frame, ks, ke, "requestId") -> requestId = scalar(frame, vs, ve)
                JsonScan.regionEquals(frame, ks, ke, "values") -> values = vs
                JsonScan.regionEquals(frame, ks, ke, "exit") -> exit = vs
            }
            true
        }
        return when (tag) {
            "Chunk" -> chunk(frame, requestId, values)
            "Exit" -> exit(frame, requestId, exit)
            "Defect" -> ServerFrame.Defect(frame)
            "Pong" -> ServerFrame.Pong
            else -> ServerFrame.Unknown(tag)
        }
    }

    private fun chunk(frame: String, requestId: String, values: Int): ServerFrame {
        val out = ArrayList<IntRange>(4)
        if (values >= 0) JsonScan.forEachElement(frame, values) { s, e -> out.add(s until e) }
        return ServerFrame.Chunk(requestId, frame, out)
    }

    private fun exit(frame: String, requestId: String, at: Int): ServerFrame {
        var exitTag = ""
        var value: String? = null
        var cause: String? = null
        if (at >= 0) JsonScan.forEachField(frame, at) { ks, ke, vs, ve ->
            when {
                JsonScan.regionEquals(frame, ks, ke, "_tag") -> exitTag = scalar(frame, vs, ve)
                JsonScan.regionEquals(frame, ks, ke, "value") -> value = frame.substring(vs, ve)
                JsonScan.regionEquals(frame, ks, ke, "cause") -> cause = frame.substring(vs, ve)
            }
            true
        }
        return ServerFrame.Exit(requestId, exitTag, value, cause, cause?.let(::causeTags).orEmpty())
    }

    private fun causeTags(cause: String): List<String> {
        if (!cause.startsWith('[')) return emptyList()
        val tags = ArrayList<String>(1)
        JsonScan.forEachElement(cause, 0) { s, _ ->
            if (cause[s] == '{') tagOf(cause, s)?.let(tags::add)
        }
        return tags
    }

    private fun tagOf(s: String, at: Int): String? {
        JsonScan.forEachField(s, at) { ks, ke, vs, ve ->
            if (JsonScan.regionEquals(s, ks, ke, "_tag")) return scalar(s, vs, ve)
            true
        }
        return null
    }

    /** Request ids are strings on the wire; a bare number is accepted too. */
    private fun scalar(s: String, start: Int, end: Int): String =
        JsonScan.plainString(s, start, end) ?: s.substring(start, end)
}
