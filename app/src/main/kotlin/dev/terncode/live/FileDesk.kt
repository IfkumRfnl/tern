package dev.terncode.live

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.RemoteFile
import dev.terncode.calls.Took
import dev.terncode.calls.writeTo
import dev.terncode.feature.thread.view.AttachmentMark
import java.io.DataInputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.OutputStream
import java.util.UUID
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Files of the machines that the user looks at or hands to another app, and PDFs on the web linked in messages ([web], the
 * guarded [WebFetch]; never through a machine). A copy is kept for a while; the oldest go.
 */
internal class FileDesk(private val folder: File, private val calls: (String) -> MachineCalls, private val web: WebFetch = WebFetch.Pdfs) {
    private val turns = Semaphore(3)

    suspend fun attachment(environmentId: String, id: String, name: String, failed: (String) -> Unit = {}): File? = fetch(environmentId, buildJsonObject {
        put("_tag", "attachment")
        put("attachmentId", id)
        if (name.isNotBlank()) put("fileName", name.trim().take(MOST_NAME))
    }, name, again = false, failed = failed)

    /** A picture of a message, one a tool opened or answered with, or one written into a message ([PictureResources]). */
    suspend fun picture(environmentId: String, picture: AttachmentMark): File? {
        if (PictureResources.isInline(picture)) return inline(picture)
        val resource = PictureResources.of(picture) ?: return attachment(environmentId, picture.id, picture.name)
        return fetch(environmentId, resource, picture.name, again = false)
    }

    private suspend fun inline(picture: AttachmentMark): File? = withContext(Dispatchers.IO) {
        val to = File(File(folder, "inline" + hashOf(picture.id)), clean(picture.name))
        if (to.exists() || PictureResources.writeInline(picture, to)) to.also { trim(it) } else null
    }

    /** [again]: it may have changed since. [most]: how large it may be, null for as large as there is room. Null: it did not come, and [failed] says why. */
    suspend fun fetch(environmentId: String, resource: JsonObject, name: String, again: Boolean, most: Long? = null, seen: Seen = { _, _ -> }, failed: (String) -> Unit = {}): File? = turns.withPermit {
        withContext(Dispatchers.IO) {
            val to = File(File(folder, hashOf(environmentId).take(12) + hashOf("$environmentId/$resource")), clean(name))
            if (to.exists() && !again) return@withContext to.also { it.setLastModified(System.currentTimeMillis()) }
            to.parentFile?.mkdirs()
            val part = File(to.parentFile, UUID.randomUUID().toString())
            val machine = calls(environmentId)
            try {
                val took = machine.file(resource).takeInto(part, most ?: roomOf(folder), seen)
                if (took != Took.Whole) return@withContext null.also { failed(took.words(machine.name, most)) }
                if (!part.renameTo(to)) return@withContext null.also { failed(Took.TooLarge.words(machine.name)) }
            } finally {
                part.delete()
            }
            trim(to)
            to
        }
    }

    /**
     * T3 ThreadFeed: a PDF linked in a message opens in the app's PDF view (`preparePdfPreview`: what came must begin as a
     * PDF does). Only what [WebFetch] allows, at most [WebFetch.MOST_PDF]; kept a day. Null: not one, refused, or it did not come.
     */
    suspend fun webPdf(url: String): File? {
        val source = url.substringBefore('#')
        if (!isWebPdf(source) || !WebFetch.isAllowed(source, plain = true)) return null
        return turns.withPermit {
            withContext(Dispatchers.IO) {
                val to = File(File(folder, "web" + hashOf(source)), clean(nameOf(source)))
                if (to.isFile && System.currentTimeMillis() - to.lastModified() < WEB_KEPT) return@withContext to
                to.parentFile?.mkdirs()
                val part = File(to.parentFile, UUID.randomUUID().toString())
                val isThere = web.into(source, part, WebFetch.MOST_PDF, plain = true, pdf = true) && isPdf(part)
                if (isThere) to.delete()
                if (!isThere || !part.renameTo(to)) {
                    part.delete()
                    return@withContext null
                }
                trim(to)
                to
            }
        }
    }

    private fun isPdf(file: File): Boolean = try {
        val header = ByteArray(PDF_HEADER.size)
        DataInputStream(file.inputStream()).use { it.readFully(header) }
        header.contentEquals(PDF_HEADER)
    } catch (_: IOException) {
        false
    }

    private fun trim(keep: File) {
        var bytes = 0L
        for (file in folder.walk().filter { it.isFile }.sortedByDescending { it.lastModified() }.toList()) {
            bytes += file.length()
            if (bytes > MOST_DISK && file != keep) file.delete()
        }
    }

    /** All of one machine. */
    fun forget(environmentId: String) {
        val mine = hashOf(environmentId).take(12)
        folder.listFiles().orEmpty().filter { it.name.startsWith(mine) }.forEach { it.deleteRecursively() }
    }

    /** Bytes on the phone. */
    fun size(): Long = folder.walk().filter { it.isFile }.sumOf { it.length() }

    fun clear() {
        folder.deleteRecursively()
    }

    companion object {
        private val PDF_HEADER = "%PDF-".toByteArray()
        private const val MOST_NAME = 255
        private const val MOST_DISK = 200L shl 20
        private const val WEB_KEPT = 86_400_000L

        /** T3 `isPdfPreviewUri`: an address on the web whose path ends in `.pdf`. */
        fun isWebPdf(address: String): Boolean = try {
            val uri = java.net.URI(address)
            (uri.scheme.equals("https", true) || uri.scheme.equals("http", true)) && uri.path.orEmpty().endsWith(".pdf", ignoreCase = true)
        } catch (_: java.net.URISyntaxException) {
            false
        }

        private fun nameOf(source: String): String = try {
            java.net.URI(source).path.orEmpty().substringAfterLast('/')
        } catch (_: java.net.URISyntaxException) {
            ""
        }.ifEmpty { "Document.pdf" }

        /** As a name of a file, whatever a machine calls it. */
        fun clean(name: String): String = name.substringAfterLast('/').substringAfterLast('\\').filter { it >= ' ' && it !in "\u007F:*?\"<>|" }.trim().trim('.').takeLast(120).ifEmpty { "file" }
    }
}

/** [writeTo], ended when nobody waits for it any more. Closes [out]. */
internal suspend fun RemoteFile.take(out: OutputStream, most: Long, seen: Seen = { _, _ -> }): Took = coroutineScope {
    val watch = launch(start = CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            close()
        }
    }
    try {
        withContext(Dispatchers.IO) {
            try {
                out.use { writeTo(it, most, seen) }
            } catch (_: IOException) {
                Took.TooLarge
            }
        }
    } finally {
        watch.cancel()
    }
}

private suspend fun RemoteFile.takeInto(file: File, most: Long, seen: Seen): Took {
    val out = try {
        file.outputStream()
    } catch (_: IOException) {
        return Took.TooLarge
    }
    return take(out, most, seen)
}

/** What a file may take where [folder] is: a phone without any room left does not work well. */
internal fun roomOf(folder: File): Long = (folder.usableSpace - (256L shl 20)).coerceAtLeast(0)

/** Lets another app read one fetched file, which the user has handed to it. */
class SharedFiles : ContentProvider() {
    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException()
        return ParcelFileDescriptor.open(fileOf(checkNotNull(context), uri) ?: throw FileNotFoundException(), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String = typeOf(uri.lastPathSegment.orEmpty())

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor {
        val file = fileOf(checkNotNull(context), uri)
        val columns = (projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).filter { it == OpenableColumns.DISPLAY_NAME || it == OpenableColumns.SIZE }
        return MatrixCursor(columns.toTypedArray()).apply { if (file != null) addRow(columns.map { if (it == OpenableColumns.SIZE) file.length() else file.name }) }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
    override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0

    companion object {
        fun folder(context: Context) = File(context.cacheDir, "files")

        fun uri(context: Context, file: File): Uri =
            Uri.Builder().scheme(ContentResolver.SCHEME_CONTENT).authority("${context.packageName}.files").appendPath(checkNotNull(file.parentFile).name).appendPath(file.name).build()

        /** For another app to read; with the others it goes when there is too much. */
        fun kept(context: Context, name: String, bytes: ByteArray): File? = try {
            File(File(folder(context), UUID.randomUUID().toString().filter { it != '-' }), FileDesk.clean(name)).also {
                it.parentFile?.mkdirs()
                it.writeBytes(bytes)
            }
        } catch (_: IOException) {
            null
        }

        fun typeOf(name: String): String = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"

        /** One folder deep, as it was made; nothing that leads elsewhere. */
        private fun fileOf(context: Context, uri: Uri): File? {
            val (parent, name) = uri.pathSegments.takeIf { it.size == 2 } ?: return null
            if (!parent.all { it.isLetterOrDigit() } || FileDesk.clean(name) != name) return null
            return File(File(folder(context), parent), name).takeIf { it.isFile }
        }
    }
}

/** A file of a thread's workspace, as `assets.createUrl` names it: as a download, of any type. */
internal fun mediaFile(threadId: String, path: String): JsonObject = buildJsonObject {
    put("_tag", "media-file")
    put("threadId", threadId)
    put("path", path)
    put("disposition", "attachment")
}
