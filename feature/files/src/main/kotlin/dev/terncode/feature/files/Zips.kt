package dev.terncode.feature.files

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.zip.ZipException
import java.util.zip.ZipFile
import net.lingala.zip4j.exception.ZipException.Type
import net.lingala.zip4j.model.FileHeader

/** One file in an archive. [locked]: it opens with a password. */
internal data class ZipItem(val name: String, val size: Long, val locked: Boolean)

/** Entries past this many are listed only when asked (T3 "Load anyway"). */
internal const val LISTED = 5_000

/** An entry larger than this is not taken out on a phone. */
internal const val ENTRY_MOST = 64L shl 20

/** What came of taking an entry out. */
internal sealed interface TakenOut {
    class There(val file: File) : TakenOut

    /** The password is not this entry's, or none was given. */
    data object Wrong : TakenOut
    data object TooLarge : TakenOut
    data object Unreadable : TakenOut
}

/**
 * The files of [file], and whether there are more. The platform reads the list natively, also of a very large archive, but
 * refuses one with an encrypted entry in it as a whole: that one zip4j reads.
 */
internal fun entriesOf(file: File, all: Boolean): Pair<List<ZipItem>, Boolean> = try {
    ZipFile(file).use { z -> z.entries().asSequence().filter { !it.isDirectory }.map { ZipItem(it.name, it.size, false) }.listed(all) }
} catch (_: ZipException) {
    net.lingala.zip4j.ZipFile(file).use { z -> z.fileHeaders.asSequence().filter { !it.isDirectory }.map { ZipItem(it.fileName, it.uncompressedSize, it.isEncrypted) }.listed(all) }
}

private fun Sequence<ZipItem>.listed(all: Boolean): Pair<List<ZipItem>, Boolean> =
    if (all) toList() to false else take(LISTED + 1).toList().let { it.take(LISTED) to (it.size > LISTED) }

/** The entry [name] taken out into [folder], under its own name. The [password] is only used, never kept or written. */
internal fun takeOut(zip: File, name: String, folder: File, password: CharArray? = null): TakenOut {
    val plain = try {
        ZipFile(zip)
    } catch (_: ZipException) {
        return takeLocked(zip, name, folder, password)
    } catch (_: IOException) {
        return TakenOut.Unreadable
    }
    return try {
        plain.use { z -> z.getEntry(name)?.let { e -> write(folder, name) { z.getInputStream(e) } } ?: TakenOut.Unreadable }
    } catch (_: IOException) {
        TakenOut.Unreadable
    }
}

private fun takeLocked(zip: File, name: String, folder: File, password: CharArray?): TakenOut {
    var header: FileHeader? = null
    return try {
        net.lingala.zip4j.ZipFile(zip, password).use { z ->
            val e = z.getFileHeader(name) ?: return TakenOut.Unreadable
            header = e
            if (e.isEncrypted && (password == null || password.isEmpty())) return TakenOut.Wrong
            write(folder, name) { z.getInputStream(e) }
        }
    } catch (e: IOException) {
        val type = (e as? net.lingala.zip4j.exception.ZipException)?.type
        // The old encryption checks one byte: one wrong password in 256 gets past it and shows as broken data.
        if (header?.isEncrypted == true && type != Type.UNSUPPORTED_ENCRYPTION && type != Type.UNKNOWN_COMPRESSION_METHOD) TakenOut.Wrong else TakenOut.Unreadable
    }
}

/** Nothing is left behind of what does not come whole, or is more than [ENTRY_MOST] whatever the archive says of its size. */
private fun write(folder: File, name: String, open: () -> InputStream): TakenOut {
    // One folder deep, named in letters and digits, as the files another app may read are kept.
    val into = File(File(folder, UUID.randomUUID().toString().filter { it != '-' }), cleanName(name))
    var isWhole = false
    try {
        val input = open()
        into.parentFile?.mkdirs()
        // Closed only when it was read to its end: closing reads the rest, however much that is.
        val n = into.outputStream().use { input.copyAtMost(it, ENTRY_MOST) }
        if (n > ENTRY_MOST) return TakenOut.TooLarge
        input.close()
        isWhole = true
        return TakenOut.There(into)
    } finally {
        if (!isWhole) into.parentFile?.deleteRecursively()
    }
}

/** A name another app may be handed: the last part, without what file systems refuse. */
private fun cleanName(name: String): String =
    name.substringAfterLast('/').filter { it >= ' ' && it.code != 0x7F && it !in ":*?<>|" && it != '"' && it != '\\' }.trim().trim('.').takeLast(120).ifEmpty { "entry" }

private fun InputStream.copyAtMost(out: OutputStream, most: Long): Long {
    val part = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        val n = read(part)
        if (n < 0) return total
        total += n
        if (total > most) return total
        out.write(part, 0, n)
    }
}
