package dev.terncode.feature.files

import java.io.ByteArrayOutputStream
import java.io.InputStream

/** What `readNBytes` does, which Android has only from 13 on. */
internal fun InputStream.atMost(most: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val part = ByteArray(16 * 1024)
    while (out.size() < most) {
        val n = read(part, 0, minOf(part.size, most - out.size()))
        if (n < 0) break
        out.write(part, 0, n)
    }
    return out.toByteArray()
}
