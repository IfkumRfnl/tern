package dev.terncode.calls

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A file of any size is written whole, over a line that breaks, or it is said why not: a saved video with a wrong byte is lost. */
class RemoteFileTest {
    private fun byteAt(i: Long) = (i * 31 + i / 251).toByte()

    /** Larger than what a picture may have, and never in memory. */
    private val large = (25L shl 20) + 1

    /** Bytes from [from] on; breaks after [most] of them. */
    private inner class Bytes(private var from: Long, private val size: Long, private var most: Long) : InputStream() {
        override fun read() = throw UnsupportedOperationException()
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (from >= size) return -1
            if (most <= 0) throw IOException("broke")
            val n = minOf(len.toLong(), size - from, most).toInt()
            for (i in 0 until n) b[off + i] = byteAt(from + i)
            from += n
            most -= n
            return n
        }
    }

    private inner class Checked : OutputStream() {
        var at = 0L
        var isRight = true
        override fun write(b: Int) = throw UnsupportedOperationException()
        override fun write(b: ByteArray, off: Int, len: Int) {
            for (i in 0 until len) isRight = isRight && b[off + i] == byteAt(at + i)
            at += len
        }
    }

    private fun file(asked: MutableList<Long> = ArrayList(), open: (at: Long, time: Int) -> RemoteFile.Part) = object : RemoteFile {
        override fun open(at: Long): RemoteFile.Part {
            asked += at
            return open(at, asked.size)
        }

        override fun close() = Unit
    }

    @Test
    fun `it is written whole however large, and goes on where the line broke`() {
        for (sendsParts in listOf(true, false)) {
            val asked = ArrayList<Long>()
            var ended = 0
            val out = Checked()
            val took = file(asked) { at, time ->
                val from = if (sendsParts) at else 0L
                RemoteFile.Part(from, large, Bytes(from, large, if (time < 5) 7_000_000L * time else large)) { ended++ }
            }.writeTo(out, Long.MAX_VALUE)
            assertEquals(Took.Whole, took)
            assertEquals(large, out.at)
            assertTrue(out.isRight)
            assertTrue(asked.size > 1 && asked.zipWithNext().all { (a, b) -> a < b }, "asked $asked")
            assertEquals(asked.size, ended)
        }
    }

    @Test
    fun `why it did not come is told apart, and nothing is asked without end`() {
        fun take(most: Long = Long.MAX_VALUE, asked: MutableList<Long> = ArrayList(), out: OutputStream = Checked(), open: (Long, Int) -> RemoteFile.Part) = file(asked, open).writeTo(out, most)
        val out = Checked()
        assertEquals(Took.TooLarge, take(most = large - 1, out = out) { at, _ -> RemoteFile.Part(at, large, Bytes(at, large, large)) })
        assertEquals(0, out.at, "nothing of it is fetched")
        assertEquals(Took.TooLarge, take(most = 1000) { at, _ -> RemoteFile.Part(at, -1, Bytes(at, 1001, 9999)) }, "also when its size is not said")
        assertEquals(Took.Whole, take(most = 1000) { at, _ -> RemoteFile.Part(at, -1, Bytes(at, 1000, 9999)) })
        assertEquals(Took.TooLarge, take(out = object : OutputStream() { override fun write(b: Int) = throw IOException("full") }) { at, _ -> RemoteFile.Part(at, 10, Bytes(at, 10, 10)) })
        assertEquals(Took.Refused, take { _, _ -> throw FileRefused() })
        assertEquals(Took.Away, take { _, _ -> throw IOException() })
        // It was written anew while it came.
        assertEquals(Took.Refused, take { at, time -> RemoteFile.Part(at, if (time == 1) 1000 else 999, Bytes(at, 1000, 500)) })
        val asked = ArrayList<Long>()
        assertEquals(Took.Away, take(asked = asked) { at, _ -> RemoteFile.Part(at, 1000, Bytes(at, 1000, 0)) })
        assertEquals(3, asked.size)
        assertEquals(Took.Whole, take { at, _ -> RemoteFile.Part(at, 0, Bytes(0, 0, 0)) }, "an empty file")
    }
}
