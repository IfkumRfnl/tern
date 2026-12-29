package dev.terncode.live

import dev.terncode.feature.composer.model.Attachment
import dev.terncode.feature.composer.model.AttachmentKind
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.nio.file.Files

/** The snapshot saved by [AttachDesk]. It contains no upload jobs or other live state. */
internal class AttachmentRow(
    val draftKey: String,
    val now: Attachment,
    val environmentId: String?,
    val since: Long,
    val message: String?,
    val isStored: Boolean,
)

/** Only called under the desk's file lock. The version 2 format is shared with earlier builds. */
internal class AttachmentIndex(private val folder: File, private val notice: (String) -> Unit) {
    private val index = File(folder, INDEX)
    private val whole = WholeFile(index)
    private val removals = File(folder, "removed")

    /** Null means leave the files alone until another process can read them. */
    fun load(): List<AttachmentRow>? {
        val rows = read() ?: return unreadable()
        val files = folder.listFiles() ?: return if (Files.notExists(folder.toPath())) emptyList() else unreadable()
        val markers = if (Files.notExists(removals.toPath())) emptyList() else removals.listFiles()?.toList() ?: return unreadable()
        val kept = if (markers.isEmpty()) rows else finishRemovals(rows, markers) ?: return unreadable()
        if (files.none { it.name.startsWith(BAD) }) {
            val known = kept.mapTo(HashSet()) { it.now.id }
            for (file in files) if (file.name != INDEX && file.name !in known) file.delete()
        }
        return kept
    }

    private fun unreadable(): Nothing? {
        notice("The attached files cannot be read right now. Close the app and open it again")
        return null
    }

    /** An I/O error can be temporary. A truncated or invalid index is kept aside with its files. */
    private fun read(): List<AttachmentRow>? {
        if (Files.notExists(index.toPath())) return emptyList()
        return try {
            DataInputStream(index.inputStream().buffered()).use(::readAll)
        } catch (_: EOFException) {
            damaged()
        } catch (_: IllegalArgumentException) {
            damaged()
        } catch (_: IOException) {
            null
        }
    }

    private fun damaged(): List<AttachmentRow>? {
        notice("The files attached before could not be read. Attach them again")
        val aside = generateSequence(0) { it + 1 }.map { File(folder, BAD + it) }.first { !it.exists() }
        return if (index.renameTo(aside)) emptyList() else null
    }

    /** A machine was explicitly removed while the index was unavailable. No name or file contents go into the marker. */
    fun deferRemoval(environmentId: String) {
        val marker = File(removals, hashOf(environmentId))
        val saved = try {
            removals.mkdirs()
            marker.outputStream().use { it.fd.sync() }
            true
        } catch (_: IOException) {
            false
        }
        notice(if (saved) "Reopen the app to finish removing this machine's attached files" else "Some attached files could not be removed from this phone")
    }

    /** Apply only explicit removals, before a recovered attachment can be shown or uploaded. */
    private fun finishRemovals(rows: List<AttachmentRow>, markers: List<File>): List<AttachmentRow>? {
        val removed = markers.mapTo(HashSet()) { it.name }
        val checked = HashMap<String, Boolean>()
        fun matches(id: String) = checked.getOrPut(id) { hashOf(id) in removed }
        val (gone, kept) = rows.partition { row ->
            '/' in row.draftKey && matches(row.draftKey.substringBefore('/')) ||
                row.message != null && row.environmentId != null && matches(row.environmentId)
        }
        if (gone.isNotEmpty() && !write(kept)) return null
        for (row in gone) row.now.path?.let { File(it).delete() }
        // Do not accept files from a newly paired machine while its old marker is still present.
        return kept.takeIf { markers.all { it.delete() } }
    }

    private fun readAll(data: DataInputStream): List<AttachmentRow> {
        require(data.readInt() == VERSION)
        return List(data.readInt().also { require(it in 0..MOST_ALL) }) {
            val id = data.text()
            val draftKey = data.text()
            val kind = AttachmentKind.valueOf(data.text())
            val name = data.text()
            val mime = data.text()
            val size = data.readLong()
            val environment = data.text().ifEmpty { null }
            val remote = data.text().ifEmpty { null }
            val since = data.readLong()
            val message = data.text().ifEmpty { null }
            val isStored = data.readBoolean()
            // Remote-only attachments can have a server id instead of a local file name.
            val file = File(folder, id).takeIf { it.name == id && !id.startsWith(INDEX) && it.isFile }
            val now = Attachment(id, kind, name, mime = mime, size = size, path = file?.path, remoteId = remote)
            AttachmentRow(draftKey, now, environment, since, message, isStored)
        }
    }

    fun write(rows: List<AttachmentRow>): Boolean = rows.size <= MOST_ALL && whole.write { data ->
        data.writeInt(VERSION)
        data.writeInt(rows.size)
        for (r in rows) {
            data.text(r.now.id)
            data.text(r.draftKey)
            data.text(r.now.kind.name)
            data.text(r.now.name)
            data.text(r.now.mime)
            data.writeLong(r.now.size)
            data.text(r.environmentId.orEmpty())
            data.text(r.now.remoteId.orEmpty())
            data.writeLong(r.since)
            data.text(r.message.orEmpty())
            data.writeBoolean(r.isStored)
        }
    }

    private companion object {
        const val INDEX = "index"
        const val BAD = "index.bad."
        const val VERSION = 2
        const val MOST_ALL = 10_000
    }
}
