package dev.terncode.live

import dev.terncode.feature.thread.view.VideoStream
import java.io.IOException
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * The bytes of a video on the web as a player asks for them, through the guarded [WebFetch] at every request. It holds at most
 * [MOST_HELD] of them in memory and none on the disk. [open]: the video from a place on, null when it does not come.
 */
internal class WebStream(private val open: (from: Long) -> WebFetch.Fetched?, private val closer: Executor = CLOSER) : VideoStream.Bytes {
    private val pieces = object : LinkedHashMap<Long, ByteArray>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?) = size > MOST_HELD / PIECE
    }

    /** What comes now, and where it is. */
    @Volatile
    private var coming: WebFetch.Fetched? = null
    private var at = 0L

    @Volatile
    private var size = UNKNOWN

    @Volatile
    private var isClosed = false

    @Synchronized
    override fun size(): Long {
        if (size == UNKNOWN && !isClosed) try {
            goTo(0)
        } catch (_: IOException) {
        }
        return maxOf(size, -1)
    }

    @Synchronized
    override fun read(at: Long, into: ByteArray, offset: Int, count: Int): Int {
        if (isClosed || at < 0 || size >= 0 && at >= size) return -1
        val from = at / PIECE * PIECE
        val piece = pieces[from] ?: fetch(from) ?: return -1
        val n = minOf(count, piece.size - (at - from).toInt())
        if (n <= 0) return -1
        piece.copyInto(into, offset, (at - from).toInt(), (at - from).toInt() + n)
        return n
    }

    /** One piece, tried again once: a connection that lay idle while the player was paused is often gone. */
    private fun fetch(from: Long): ByteArray? {
        repeat(2) {
            if (isClosed) return null
            try {
                if (!goTo(from)) return null
                val body = coming?.body ?: return null
                val bytes = ByteArray(PIECE)
                var n = 0
                while (n < PIECE) {
                    val got = body.read(bytes, n, PIECE - n)
                    if (got < 0) break
                    n += got
                    at += got
                }
                if (isClosed) return null
                val isEnd = n < PIECE
                // It broke off before its end.
                if (isEnd && size >= 0 && from + n < size) throw IOException()
                if (isEnd && size < 0) size = from + n
                return (if (isEnd) bytes.copyOf(n) else bytes).also { if (n > 0) pieces[from] = it }
            } catch (_: IOException) {
                drop()
            }
        }
        return null
    }

    /** What comes next is the byte at [to]: read on to there when it is near, else asked for. */
    private fun goTo(to: Long): Boolean {
        if (coming == null || to < at || to - at > NEAR) {
            drop()
            val got = open(to) ?: return false
            coming = got
            at = got.from
            if (isClosed || at > to) return false.also { drop() }
            if (got.total >= 0) size = got.total else if (size == UNKNOWN) size = -1
            // A server that sends no parts sends all of it: what lies before is read past, but not without end.
            if (to - at > MOST_PASSED) return false.also { drop() }
        }
        val body = coming?.body ?: return false
        val rest = ByteArray(16 shl 10)
        while (at < to) {
            if (isClosed) return false
            val n = body.read(rest, 0, minOf(rest.size.toLong(), to - at).toInt())
            if (n < 0) throw IOException()
            at += n
        }
        return true
    }

    private fun drop() {
        val old = coming ?: return
        coming = null
        closer.execute(old::end)
    }

    override fun close() {
        isClosed = true
        // Ends what is waited for, too.
        coming?.let { closer.execute(it::end) }
    }

    companion object {
        const val PIECE = 256 shl 10
        const val MOST_HELD = 8 shl 20
        private const val NEAR = 512L shl 10
        private const val MOST_PASSED = 64L shl 20
        private const val UNKNOWN = -2L

        /** A connection is not closed on the main thread. */
        private val CLOSER = Executors.newSingleThreadExecutor { Thread(it, "video-close").apply { isDaemon = true } }
    }
}
