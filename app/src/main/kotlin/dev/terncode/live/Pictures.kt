package dev.terncode.live

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.util.UUID

/** What was picked, read off the main thread: a name, a kind, and the bytes. */
internal class PickedUri(private val context: Context, private val uri: Uri, private val isOurs: Boolean = false) {
    private val resolver: ContentResolver get() = context.contentResolver

    fun picked(): Picked {
        // Another app answers the picker: it may not name a file of ours, which only we can open.
        val authority = uri.authority.orEmpty()
        require(uri.scheme == ContentResolver.SCHEME_CONTENT && authority.isNotEmpty()) { "not a picker's answer" }
        require(isOurs || !authority.substringAfter('@').startsWith("${context.packageName}.")) { "ours" }
        val mime = resolver.getType(uri).orEmpty().lowercase().substringBefore(';').trim()
        return Picked(AttachNames.clean(name(), mime), mime.ifEmpty { AttachNames.BYTES }, { if (isOurs) CameraFile.drop(context, uri) }) { open() }
    }

    private fun open(): InputStream = resolver.openInputStream(uri) ?: throw FileNotFoundException()

    private fun name(): String = try {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    } catch (_: RuntimeException) {
        null
    }.orEmpty()
}

/**
 * A picture larger than an agent sees is made smaller before it goes up, unless [resizes] is off; one of a kind T3 does not take
 * becomes a JPEG. When this phone cannot read or write it, it goes as it is (T3 `fitComposerImageFile`, composerImageFit.ts at
 * bd8b92385). One too large for a picture that must stay what it is (it moves, or [resizes] is off) goes as a file, whole.
 */
internal fun prepare(picked: Picked, file: File, resizes: Boolean = true): Prepared {
    copyOf(picked, file)
    val mime = if (picked.mime == "image/jpg") "image/jpeg" else picked.mime
    if (!mime.startsWith("image/") || mime == "image/svg+xml") return Prepared(picked.name, mime, false)
    val isTaken = mime in IMAGES
    val isLarge = file.length() > MOST_BYTES
    if (isTaken && !isLarge && (!resizes || mime !in SCALED || !isOverEdge(file))) return Prepared(picked.name, mime, true)
    if (isTaken && isLarge && (!resizes || mime !in SCALED)) return Prepared(picked.name, mime, false)
    val asPng = mime == "image/png"
    val made = File(file.path + ".made")
    val isMade = try {
        render(file, made, if (resizes) LONGEST else LONGEST_READ, asPng) && made.renameTo(file)
    } catch (_: Exception) {
        false
    } finally {
        made.delete()
    }
    if (!isMade) return Prepared(picked.name, mime, isTaken)
    return if (asPng || mime == "image/jpeg") Prepared(picked.name, mime, true) else Prepared(picked.name.substringBeforeLast('.') + ".jpg", "image/jpeg", true)
}

/** Read from the file's head. */
private fun isOverEdge(file: File): Boolean {
    val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, size)
    return maxOf(size.outWidth, size.outHeight) > LONGEST
}

/** Upright, and no more than T3 takes: a PNG can be larger than it was, so it is made smaller a few times if it must be. */
private fun render(from: File, to: File, edge: Int, asPng: Boolean): Boolean {
    var bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(from)) { decoder, info, _ ->
        val scale = edge.toFloat() / maxOf(info.size.width, info.size.height)
        if (scale < 1) decoder.setTargetSize(maxOf(1, (info.size.width * scale).toInt()), maxOf(1, (info.size.height * scale).toInt()))
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }
    try {
        for (shrinks in 0..MOST_SHRINKS) {
            if (!to.outputStream().use { bitmap.compress(if (asPng) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, QUALITY, it) }) return false
            if (to.length() <= MOST_BYTES) return true
            val scale = kotlin.math.sqrt(MOST_BYTES.toDouble() / to.length()) * 0.9
            val smaller = Bitmap.createScaledBitmap(bitmap, maxOf(1, (bitmap.width * scale).toInt()), maxOf(1, (bitmap.height * scale).toInt()), true)
            if (smaller !== bitmap) bitmap.recycle()
            bitmap = smaller
        }
        return false
    } finally {
        bitmap.recycle()
    }
}

/** T3's PROVIDER_SEND_TURN_MAX_IMAGE_BYTES and IMAGE_ATTACHMENT_MAX_EDGE. */
private const val MOST_BYTES = 10L shl 20
private const val LONGEST = 2000

/** With resizing off a picture of another kind is still decoded here: no larger than memory holds. */
private const val LONGEST_READ = 4096
private const val QUALITY = 85
private const val MOST_SHRINKS = 3

/** Those that keep what they are when they are made smaller: a GIF would lose its motion. */
private val SCALED = setOf("image/png", "image/jpeg")

/** Where the camera app puts its picture: one file, under a name that nobody can guess, which only it is let into. */
class CameraFile : ContentProvider() {
    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val file = fileOf(checkNotNull(context), uri) ?: throw FileNotFoundException()
        if ('w' in mode) file.parentFile?.mkdirs()
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))
    }

    override fun getType(uri: Uri) = "image/jpeg"

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor {
        val file = fileOf(checkNotNull(context), uri)
        val columns = (projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).filter { it == OpenableColumns.DISPLAY_NAME || it == OpenableColumns.SIZE }
        return MatrixCursor(columns.toTypedArray()).apply {
            if (file != null) addRow(columns.map { if (it == OpenableColumns.SIZE) file.length() else "photo.jpg" })
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
    override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0

    companion object {
        /** The composer's own camera writes here too: [clean] takes what it leaves. */
        internal fun folder(context: Context) = File(context.cacheDir, "camera")

        /** Main thread: nothing is written yet. */
        fun make(context: Context): Uri =
            Uri.Builder().scheme(ContentResolver.SCHEME_CONTENT).authority("${context.packageName}.camera").appendPath(UUID.randomUUID().toString()).build()

        /** It has been read. Not on the main thread. */
        fun drop(context: Context, uri: Uri) {
            fileOf(context, uri)?.delete()
        }

        /** What was taken and never read. Not on the main thread. */
        fun clean(context: Context) {
            for (old in folder(context).listFiles().orEmpty()) if (System.currentTimeMillis() - old.lastModified() > DAY) old.delete()
        }

        private fun fileOf(context: Context, uri: Uri): File? = uri.lastPathSegment?.takeIf { uri.pathSegments.size == 1 && it.length == 36 && it.all { c -> c in '0'..'9' || c in 'a'..'f' || c == '-' } }?.let { File(folder(context), it) }

        private const val DAY = 86_400_000L
    }
}
