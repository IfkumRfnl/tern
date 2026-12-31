package dev.terncode.feature.thread.view

import android.media.MediaDataSource

/** A video or a sound that is played while it comes: nothing of it is kept, so it may be of any size. */
fun interface VideoStream {
    fun open(): Bytes

    /** One reader's bytes of it. Read on any thread, one at a time; [close] on any, also while it is read, and never waits. */
    interface Bytes {
        /** -1 where the web does not say. */
        fun size(): Long

        /** Why no more of it comes, for the user; null while nothing is wrong. A player only sees that it ends. */
        val trouble: String? get() = null

        /** How many came, at least one; -1 at the end, or when they do not come. */
        fun read(at: Long, into: ByteArray, offset: Int, count: Int): Int
        fun close()
    }
}

/** For the platform's player and its reader of frames. */
class StreamSource(private val bytes: VideoStream.Bytes) : MediaDataSource() {
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int = if (size == 0) 0 else bytes.read(position, buffer, offset, size)
    override fun getSize(): Long = bytes.size()
    override fun close() = bytes.close()
}
