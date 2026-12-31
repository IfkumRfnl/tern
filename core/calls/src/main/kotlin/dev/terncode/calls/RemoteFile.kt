package dev.terncode.calls

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * A file of a machine's, read from any place in it on, as T3's app gives its player and its downloads the signed address:
 * it may be of any size, and what is not read does not come. [open] waits, so it is not for the main thread.
 */
interface RemoteFile {
    /** What comes from [at] on, or from before it: a server may send all of it. Throws [FileRefused], or [IOException] when the machine cannot be reached. */
    fun open(at: Long): Part

    /** For good, also while [open] waits or while the [Part] it gave is read, which end then. Does not wait itself. */
    fun close()

    /** [from]: where in the file [body] begins. [total]: of the whole file, -1 where it is not said. [end] on any thread but the main one, also while [body] is read. */
    class Part(val from: Long, val total: Long, val body: InputStream, private val cut: () -> Unit = {}) {
        fun end() = cut()
    }

    /** There is no way to one. */
    object None : RemoteFile {
        override fun open(at: Long): Part = throw IOException("no machine")
        override fun close() = Unit
    }

    companion object {
        private val RANGE = Regex("bytes (\\d+)-\\d*/(\\d+|\\*)")

        /** `bytes 100-199/1234`: where it begins, and of how many; -1 for what is not said. */
        fun rangeOf(said: String?): Pair<Long, Long> {
            val m = said?.let(RANGE::matchEntire) ?: return -1L to -1L
            return (m.groupValues[1].toLongOrNull() ?: -1L) to (m.groupValues[2].toLongOrNull() ?: -1L)
        }
    }
}

/** The machine answered, and does not give it: it is gone, was replaced, or may not be read. Asking again does not help. */
class FileRefused : IOException("refused")

/** How it went with a file. */
enum class Took {
    Whole,

    /** Larger than what it may have here. */
    TooLarge,
    Refused,

    /** The machine is not there, or the line broke and did not come back. */
    Away;

    /** For the user. [most]: what [TooLarge] was measured with; null for the room on the phone. */
    fun words(machine: String, most: Long? = null): String = when (this) {
        Whole -> ""
        TooLarge -> if (most == null) "There is not enough room on this phone" else "The file is larger than ${most shr 20} MB"
        Refused -> "$machine cannot read the file. It may have moved or changed"
        Away -> "The connection to $machine was lost"
    }
}

/**
 * All of it into [out], if it has no more than [most] bytes. There is no limit on the time, only on that without a byte. A line
 * that breaks is taken up where it broke. [seen]: how much is there, and of how much (-1: not known). Not on the main thread.
 */
fun RemoteFile.writeTo(out: OutputStream, most: Long, seen: (Long, Long) -> Unit = { _, _ -> }): Took {
    val buffer = ByteArray(64 shl 10)
    var at = 0L
    var total = -1L
    var inVain = 0
    while (true) {
        val part = try {
            open(at)
        } catch (_: FileRefused) {
            return Took.Refused
        } catch (_: IOException) {
            return Took.Away
        }
        val before = at
        try {
            // Another file by now: its rest does not fit to what is here.
            if (part.from > at || total >= 0 && part.total >= 0 && part.total != total) return Took.Refused
            if (part.total >= 0) total = part.total
            if (total > most) return Took.TooLarge
            var passed = at - part.from
            while (true) {
                val n = part.body.read(buffer)
                if (n < 0) break
                val old = minOf(passed, n.toLong()).toInt()
                passed -= old
                if (at + n - old > most) return Took.TooLarge
                try {
                    out.write(buffer, old, n - old)
                } catch (_: IOException) {
                    return Took.TooLarge
                }
                at += n - old
                seen(at, total)
            }
            if (total < 0 || at >= total) return if (at > 0 || total == 0L) Took.Whole else Took.Refused
        } catch (_: IOException) {
            // The line broke.
        } finally {
            part.end()
        }
        inVain = if (at > before) 0 else inVain + 1
        if (inVain == TRIES) return Took.Away
    }
}

private const val TRIES = 3
