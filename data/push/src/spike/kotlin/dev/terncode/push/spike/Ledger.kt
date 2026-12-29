package dev.terncode.push.spike

import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import kotlin.io.path.createDirectories

/**
 * At most [cap] requests in any 24 hours, over all runs. A request is written down and flushed before it is made, so a
 * crash can only count too many. Held open and locked: one sender at a time.
 */
class Ledger private constructor(private val channel: FileChannel, private val time: Time, private val cap: Int) : AutoCloseable {
    private val times = ArrayList<Long>()

    init {
        val text = ByteArray(channel.size().toInt()).also { channel.position(0).read(ByteBuffer.wrap(it)) }.decodeToString()
        for (line in text.lines()) {
            if (line.isNotEmpty()) times += checkNotNull(line.toLongOrNull()) { "the ledger is damaged; not sending" }
        }
        channel.position(channel.size())
    }

    /** Times in the future (a clock set back) count as recent. */
    fun left(): Int = cap - times.count { it > time.now() - DAY_MS }

    fun spend(): Boolean {
        if (left() <= 0) return false
        val now = time.now()
        channel.write(ByteBuffer.wrap("$now\n".encodeToByteArray()))
        channel.force(true)
        times += now
        return true
    }

    override fun close() = channel.close()

    companion object {
        const val MAX_PER_DAY = 100
        private const val DAY_MS = 24 * 3_600_000L

        fun open(file: Path, time: Time, cap: Int = MAX_PER_DAY): Ledger {
            require(cap in 1..MAX_PER_DAY) { "the cap can be lowered, not raised" }
            file.toAbsolutePath().parent.createDirectories()
            val channel = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE)
            try {
                val lock = try { channel.tryLock(Long.MAX_VALUE - 1, 1, false) } catch (_: OverlappingFileLockException) { null }
                checkNotNull(lock) { "another sender is running" }
                return Ledger(channel, time, cap)
            } catch (e: Throwable) {
                channel.close()
                throw e
            }
        }
    }
}
