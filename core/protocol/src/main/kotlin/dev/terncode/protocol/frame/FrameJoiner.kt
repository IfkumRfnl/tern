// Ported from T3 Code packages/shared/src/socketFrameParts.ts at 58a4e59 (MIT, see NOTICE).
package dev.terncode.protocol.frame

/**
 * Joins the parts of large frames. Every part but the last starts with U+001E.
 * Not thread safe: one instance per socket, called from the socket's reader.
 */
class FrameJoiner {
    private val pending = StringBuilder()

    /** The whole frame, or null when [message] was a part and more follow. */
    fun accept(message: String): String? {
        if (message.startsWith(PART_PREFIX)) {
            pending.append(message, 1, message.length)
            return null
        }
        if (pending.isEmpty()) return message
        val whole = pending.append(message).toString()
        pending.setLength(0)
        pending.trimToSize()
        return whole
    }

    companion object {
        const val PART_PREFIX = '\u001e'
        const val QUERY_PARAM = "frameParts"
    }
}
