package dev.terncode.sync

import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException

/**
 * Reads the values of one stream on the decode pool and hands them to the sync thread in the order of the wire. What is
 * ready together arrives together and is applied and shown as one change.
 *
 * Work is bounded by the acknowledgements: [received] is told when a chunk was applied, the caller acknowledges it then,
 * and the server keeps at most 8 chunks of a stream unacknowledged (S1). [MAX_PENDING_CHARS] is the limit behind that.
 */
class DecodeLane<T>(private val pool: Executor, private val sync: Executor, private val decode: (String) -> T, private val sink: StreamSink<T>) {
    private class Chunk<T>(values: List<String>, val applied: () -> Unit) {
        val chars = values.sumOf { it.length }

        /** Let go as soon as it was read: the text can be as large as what came of it. */
        var values: List<String>? = values
        var read: List<T>? = null
        var isBroken = false
        val isReady get() = read != null || isBroken

        fun broken() {
            isBroken = true
            values = null
        }
    }

    private val lock = Any()
    private val chunks = ArrayDeque<Chunk<T>>()
    private var pending = 0L
    private var isScheduled = false

    @Volatile
    private var isClosed = false

    /** From any thread, in the order of the wire. [applied] is called on the sync thread. */
    fun received(values: List<String>, applied: () -> Unit) {
        val chunk = Chunk<T>(values, applied)
        val isTooMuch = synchronized(lock) {
            if (isClosed) return
            chunks += chunk
            pending += chunk.chars
            pending > MAX_PENDING_CHARS && chunks.size > 1
        }
        if (!isTooMuch && execute(pool) { read(chunk) }) return
        synchronized(lock) { chunk.broken() }
        schedule()
    }

    /** False: [on] has ended, and takes nothing any more. */
    private fun execute(on: Executor, task: () -> Unit): Boolean = try {
        on.execute(task)
        true
    } catch (_: RejectedExecutionException) {
        false
    }

    /** Nothing is delivered after this. */
    fun close() {
        synchronized(lock) {
            isClosed = true
            chunks.clear()
            pending = 0
        }
    }

    private fun read(chunk: Chunk<T>) {
        val values = synchronized(lock) { if (isClosed) null else chunk.values } ?: return
        var read: List<T>? = null
        try {
            read = values.map(decode)
        } catch (_: RuntimeException) {
            // A value that cannot be read.
        } catch (_: StackOverflowError) {
            // One that is too deep for it.
        } catch (_: OutOfMemoryError) {
            // One that is too large: it is let go, and the app goes on.
        } finally {
            // Also when something else is thrown: a chunk that never gets ready would hold the stream up for ever.
            synchronized(lock) {
                if (read == null) chunk.broken()
                chunk.read = read
                chunk.values = null
            }
            schedule()
        }
    }

    private fun schedule() {
        synchronized(lock) {
            if (isScheduled || isClosed || chunks.firstOrNull()?.isReady != true) return
            isScheduled = true
        }
        // The machine's thread has ended: nobody waits.
        if (!execute(sync, ::deliver)) close()
    }

    private fun deliver() {
        val ready = ArrayList<Chunk<T>>()
        synchronized(lock) {
            isScheduled = false
            while (!isClosed && chunks.firstOrNull()?.isReady == true) ready += chunks.removeFirst().also { pending -= it.chars }
        }
        val good = ready.takeWhile { !it.isBroken }
        try {
            if (good.isNotEmpty()) deliver(good)
        } finally {
            if (good.size < ready.size && !isClosed) {
                close()
                sink.failed(StreamFailure.Unreadable)
            }
        }
    }

    private fun deliver(good: List<Chunk<T>>) {
        try {
            sink.received(good.flatMap { checkNotNull(it.read) })
        } finally {
            // Whatever the sink made of them: without the acknowledgement the server stops sending.
            good.forEach { it.applied() }
        }
    }

    private companion object { const val MAX_PENDING_CHARS = 16L * 1024 * 1024 }
}
