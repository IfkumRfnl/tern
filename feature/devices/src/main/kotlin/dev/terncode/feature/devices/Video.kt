// The stream formats are those of packages/client-runtime/src/device/stream.ts of T3 Code at 58a4e59 (MIT, see NOTICE).
package dev.terncode.feature.devices

import java.nio.ByteBuffer

/** One access unit of H.264, ready for a decoder (start codes before every unit). [pts] in microseconds, or -1. */
class Packet(val bytes: ByteArray, val isKey: Boolean, val pts: Long)

/** The codec's own data: sequence and picture parameters, with start codes. */
class Setup(val sps: ByteArray, val pps: ByteArray)

object Annex {
    private val START = byteArrayOf(0, 0, 0, 1)

    /** The units in [b], each as where it begins (after the start code) and ends. */
    fun units(b: ByteArray, from: Int = 0): List<IntRange> {
        val starts = ArrayList<IntArray>()
        var i = from
        while (i + 2 < b.size) {
            if (b[i] == 0.toByte() && b[i + 1] == 0.toByte() && b[i + 2] == 1.toByte()) {
                starts += intArrayOf(if (i > from && b[i - 1] == 0.toByte()) i - 1 else i, i + 3)
                i += 3
            } else i++
        }
        return starts.mapIndexed { n, s -> s[1] until (starts.getOrNull(n + 1)?.get(0) ?: b.size) }.filter { !it.isEmpty() }
    }

    fun typeOf(b: ByteArray, unit: IntRange) = b[unit.first].toInt() and 0x1f

    fun setup(b: ByteArray, from: Int = 0): Setup? {
        val all = units(b, from)
        val sps = all.firstOrNull { typeOf(b, it) == 7 } ?: return null
        val pps = all.firstOrNull { typeOf(b, it) == 8 } ?: return null
        return Setup(START + b.copyOfRange(sps.first, sps.last + 1), START + b.copyOfRange(pps.first, pps.last + 1))
    }

    fun hasKey(b: ByteArray, from: Int = 0) = units(b, from).any { typeOf(b, it) == 5 }

    /** Out of the description that comes before a stream of length-prefixed units. Null when it is not one. */
    fun ofDescription(d: ByteArray): Setup? {
        if (d.size < 9) return null
        var at = 6
        val spsLength = word(d, at) ?: return null
        val sps = part(d, at + 2, spsLength) ?: return null
        at += 2 + spsLength
        if (at >= d.size || d[at].toInt() == 0) return null
        val ppsLength = word(d, at + 1) ?: return null
        return Setup(START + sps, START + (part(d, at + 3, ppsLength) ?: return null))
    }

    fun lengthBytes(d: ByteArray) = if (d.size > 4) (d[4].toInt() and 3) + 1 else 4

    private fun word(d: ByteArray, at: Int) = if (at + 1 < d.size) (d[at].toInt() and 0xff shl 8) or (d[at + 1].toInt() and 0xff) else null
    private fun part(d: ByteArray, at: Int, n: Int) = if (n > 0 && at + n <= d.size) d.copyOfRange(at, at + n) else null

    /** Lengths become start codes. Null when the lengths do not add up. */
    fun ofLengths(b: ByteArray, lengthBytes: Int): ByteArray? {
        var at = 0
        var count = 0
        while (at < b.size) {
            val n = length(b, at, lengthBytes) ?: return null
            at += lengthBytes + n
            count++
        }
        val out = ByteArray(b.size + count * (4 - lengthBytes))
        at = 0
        var to = 0
        while (at < b.size) {
            val n = length(b, at, lengthBytes) ?: return null
            START.copyInto(out, to)
            b.copyInto(out, to + 4, at + lengthBytes, at + lengthBytes + n)
            at += lengthBytes + n
            to += 4 + n
        }
        return out
    }

    private fun length(b: ByteArray, at: Int, size: Int): Int? {
        if (at + size > b.size) return null
        var n = 0L
        for (i in 0 until size) n = (n shl 8) or (b[at + i].toLong() and 0xff)
        return n.takeIf { it > 0 && at + size + it <= b.size }?.toInt()
    }
}

/** A message of an Android emulator's stream. */
object Semu {
    private const val MAGIC = 0x53454d55
    private const val HEAD = 16

    fun packet(raw: ByteArray): Packet {
        if (raw.size > HEAD) {
            val b = ByteBuffer.wrap(raw)
            if (b.getInt(0) == MAGIC && raw[4].toInt() == 1) return Packet(raw.copyOfRange(HEAD, raw.size), raw[5].toInt() and 1 != 0, b.getLong(8).takeIf { it >= 0 } ?: -1)
        }
        return Packet(raw, Annex.hasKey(raw), -1)
    }
}

/** Takes the stream of an iOS simulator apart: a length of four bytes, a kind, and what it is. */
class Avcc {
    class Part(val kind: Int, val bytes: ByteArray)

    private var held = ByteArray(64 * 1024)
    private var length = 0

    /** Null: what came is no such stream. */
    fun push(bytes: ByteArray, count: Int): List<Part>? {
        if (length + count > held.size) held = held.copyOf(maxOf(held.size * 2, length + count))
        bytes.copyInto(held, length, 0, count)
        length += count
        val out = ArrayList<Part>()
        var at = 0
        while (length - at >= 4) {
            val n = ByteBuffer.wrap(held, at, 4).int
            if (n < 0 || n > MOST) return null
            if (length - at - 4 < n) break
            if (n >= 1) out += Part(held[at + 4].toInt(), held.copyOfRange(at + 5, at + 4 + n))
            at += 4 + n
        }
        if (at > 0) {
            held.copyInto(held, 0, at, length)
            length -= at
        }
        return out
    }

    companion object {
        const val DESCRIPTION = 1
        const val KEY = 2
        const val DELTA = 3
        const val SEED = 4
        const val END = 7
        private const val MOST = 32 shl 20
    }
}
