// After T3 Code packages/shared/src/filePreview.ts (decodeFilePreviewText, FILE_PREVIEW_ENCODINGS) and filePreviewEncoding at bd8b92385. MIT, see NOTICE.
package dev.terncode.feature.files

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** UTF-8, then GB18030 (a superset of GBK), as T3 reads a file the machine would not read as text. */
private val Encodings = listOf(Charsets.UTF_8, Charset.forName("GB18030"))

/**
 * The text of [bytes], or null for binary data or bytes no encoding T3 tries reads. [cut]: only the start is here, so a
 * character the cut split in half at the end is dropped instead of failing.
 */
internal fun decodePreview(bytes: ByteArray, cut: Boolean): String? {
    val wide = when (val e = encodingOf(bytes)) {
        Encoding.Binary -> return null
        else -> e.charset
    }
    if (wide == null && bytes.any { it == 0.toByte() }) return null
    for (charset in if (wide == null) Encodings else listOf(wide)) {
        for (drop in 0..(if (cut) 3 else 0)) {
            if (drop > bytes.size) break
            try {
                return charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes, 0, bytes.size - drop)).toString().takeIf { Char(0) !in it }
            } catch (_: CharacterCodingException) {
            }
        }
    }
    return null
}

private enum class Encoding(val charset: Charset?) { Narrow(null), Little(Charsets.UTF_16LE), Big(Charsets.UTF_16BE), Binary(null) }

/** By the first bytes: UTF-16 with its mark or by every second byte being zero, and binary by zeros or many control bytes. */
private fun encodingOf(bytes: ByteArray): Encoding {
    fun at(i: Int) = bytes[i].toInt() and 0xff
    if (bytes.size >= 2 && at(0) == 0xff && at(1) == 0xfe) return Encoding.Little
    if (bytes.size >= 2 && at(0) == 0xfe && at(1) == 0xff) return Encoding.Big
    val n = minOf(bytes.size, SAMPLE)
    fun isControl(b: Int) = b < 32 && b != 9 && b != 10 && b != 12 && b != 13 || b == 127
    if ((0 until n).any { at(it) == 0 }) {
        val high = if (at(0) == 0) 0 else 1
        val isWide = n >= 4 && n % 2 == 0 && (0 until n).all { if (it % 2 == high) at(it) == 0 else !isControl(at(it)) }
        return if (!isWide) Encoding.Binary else if (high == 0) Encoding.Big else Encoding.Little
    }
    // A terminal's log colours its words with escapes: those are text.
    val controls = (0 until n).count { i -> isControl(at(i)) && !(at(i) == 0x1b && i + 1 < n && (at(i + 1) == 0x5b || at(i + 1) == 0x5d)) }
    return if (controls * 10 > n) Encoding.Binary else Encoding.Narrow
}

private const val SAMPLE = 512
