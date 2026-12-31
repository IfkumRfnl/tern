package dev.terncode.live

import android.graphics.ImageDecoder
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import dev.terncode.design.picture.SvgRaster
import dev.terncode.design.picture.SvgSize
import dev.terncode.feature.thread.view.AttachmentMark
import dev.terncode.feature.thread.view.Pictures
import dev.terncode.feature.thread.view.VideoStream
import dev.terncode.calls.RemoteFile
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject

/**
 * [on]: as the backend's. [decode]: not larger than so many pixels; null for what is no picture, and it may throw for want of
 * memory. [fetch]: a file of the machine's (`assets.createUrl`), for a picture a tool opened. [web]: a picture written in
 * markdown at an address on the web, through the guarded [WebFetch], never through the machine. [videos]:
 * where the videos of messages are kept ([VideoDesk]), beside the pictures.
 */
internal class PicturePorts(
    val folder: File,
    val on: (environmentId: String, missing: () -> Unit, work: (Machine) -> Unit) -> Unit,
    val fetch: suspend (environmentId: String, resource: JsonObject, into: File) -> Boolean = { _, _, _ -> false },
    val web: (url: String, into: File) -> Boolean = { url, into -> WebFetch.Web.into(url, into, WebFetch.MOST_MARKDOWN, plain = true, svg = true) },
    val videos: VideoPorts = VideoPorts(File(folder.parentFile ?: folder, "videos"), { _, _ -> RemoteFile.None }),
    /** The file of a message that has not gone yet, by the id it has on the phone ([AttachDesk]). */
    val own: (id: String) -> File? = { null },
    /** Until a picture that did not come may be asked for again: the machine is there, and nothing goes up to it. */
    val again: suspend (environmentId: String) -> Unit = {},
    val decode: (File, Int) -> ImageBitmap? = ::decodePicture,
)

/** The pictures of messages: from the machine once, then from the phone. What is on the phone has a bound and goes with its machine. */
internal class PictureDesk(private val ports: PicturePorts) {
    private class Kept(val bitmap: ImageBitmap) {
        val bytes = bitmap.width * bitmap.height * 4
    }

    /** Of the last ones that were seen. */
    private val memory = object : LinkedHashMap<String, Kept>(32, 0.75f, true) {
        var bytes = 0

        fun keep(key: String, bitmap: ImageBitmap) {
            put(key, Kept(bitmap))?.let { bytes -= it.bytes }
            bytes += getValue(key).bytes
            val all = entries.iterator()
            while (bytes > MOST_MEMORY && size > 1 && all.hasNext()) {
                bytes -= all.next().value.bytes
                all.remove()
            }
        }
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val fetching = ConcurrentHashMap<File, Deferred<Boolean>>()
    /** The workspace's revision each file of it was fetched at, in this run of the app (T3's workspaceMutationId). */
    private val revisions = ConcurrentHashMap<File, String>()
    private val turns = Semaphore(3)
    private val decoding = Semaphore(2)
    private val videos = VideoDesk(ports.videos)

    /** [forge]: where a pull request's media of a private repository are read through the machine ([ForgeMedia]). */
    fun of(environmentId: String, forge: ForgePlace? = null): Pictures = object : Pictures {
        override fun ready(picture: AttachmentMark, side: Int): ImageBitmap? = synchronized(memory) { memory[key(environmentId, picture, side)] }?.bitmap

        override suspend fun load(picture: AttachmentMark, side: Int): ImageBitmap? {
            ready(picture, side)?.let { return it }
            val file = withContext(Dispatchers.IO) { placeOf(environmentId, picture) }
            if (!withContext(Dispatchers.IO) { file.exists() } && !fetch(environmentId, picture, file, forge)) return null
            val bitmap = withContext(Dispatchers.IO) {
                file.setLastModified(System.currentTimeMillis())
                try {
                    // What is no picture is asked for anew the next time.
                    decoding.withPermit { ports.decode(file, side) }.also { if (it == null) file.delete() }
                } catch (_: IOException) {
                    // Somebody else has found it to be no picture.
                    null
                } catch (_: OutOfMemoryError) {
                    null
                }
            } ?: return null
            synchronized(memory) { memory.keep(key(environmentId, picture, side), bitmap) }
            return bitmap
        }

        override suspend fun reload(picture: AttachmentMark, side: Int, revision: String): ImageBitmap? {
            val file = fileOf(environmentId, picture)
            val seen = revisions.put(file, revision)
            // The copy on the phone may be older than the agent's last change: it is fetched again, and kept when that fails.
            if (seen != revision && withContext(Dispatchers.IO) { file.exists() } && fetch(environmentId, picture, file, forge, anew = true)) {
                val prefix = "$environmentId/${PictureResources.keyOf(picture)}/"
                synchronized(memory) { memory.keys.filter { it.startsWith(prefix) }.forEach { memory.remove(it)?.let { k -> memory.bytes -= k.bytes } } }
            }
            return load(picture, side)
        }

        override suspend fun again(tries: Int): Boolean {
            if (tries >= MOST_TRIES) return false
            delay(FIRST_PAUSE shl minOf(tries, 4))
            ports.again(environmentId)
            return true
        }

        override fun poster(video: AttachmentMark): ImageBitmap? = videos.poster(environmentId, video)

        override suspend fun loadPoster(video: AttachmentMark): ImageBitmap? = videos.loadPoster(environmentId, video, forge)

        override suspend fun video(video: AttachmentMark): File? = videos.file(environmentId, video, forge)

        override fun stream(video: AttachmentMark): VideoStream? = videos.stream(environmentId, video, forge)
    }

    /**
     * A message takes a picture along, which is called [sent] ([AttachmentMark.sent]). Its copy stays and is what the thread shows:
     * it is never fetched back over the line it just went up. Not on the main thread.
     */
    fun keep(environmentId: String, sent: String, file: File) {
        val place = File(folderOf(environmentId), hashOf(sent))
        val part = File(place.path + ".${UUID.randomUUID()}.part")
        try {
            place.parentFile?.mkdirs()
            file.copyTo(part)
            if (part.renameTo(place)) trim()
        } catch (_: IOException) {
            // Then it is fetched, as any other.
        } finally {
            part.delete()
        }
    }

    /** All of a video on the web on the phone ([VideoDesk]), to be saved or shared, fetched when it is not there yet. */
    suspend fun webVideo(environmentId: String, video: AttachmentMark): File? = videos.whole(environmentId, video)

    /** The picture's file on the phone, fetched when it is not there yet; null when it does not come. For one on the web, which has no copy of the machine's. */
    suspend fun file(environmentId: String, picture: AttachmentMark, forge: ForgePlace? = null): File? {
        val file = withContext(Dispatchers.IO) { placeOf(environmentId, picture) }
        return if (withContext(Dispatchers.IO) { file.exists() } || fetch(environmentId, picture, file, forge)) file else null
    }

    /** Once, however many ask, and to its end also when they have gone. Not [anew]: who asks as another's fetch ends finds the file. */
    private suspend fun fetch(environmentId: String, picture: AttachmentMark, file: File, forge: ForgePlace?, anew: Boolean = false): Boolean = fetching.computeIfAbsent(file) {
        scope.async {
            try {
                (!anew && file.exists()) || fetchNow(environmentId, picture, file, forge)
            } finally {
                fetching.remove(file)
            }
        }
    }.await()

    private suspend fun fetchNow(environmentId: String, picture: AttachmentMark, file: File, forge: ForgePlace?): Boolean = turns.withPermit {
        file.parentFile?.mkdirs()
        val part = File(file.path + ".${UUID.randomUUID()}.part")
        val resource = PictureResources.of(picture)
        val web = PictureResources.webOf(picture)
        val media = web?.let { ForgeMedia.resource(it, forge) }
        val isThere = when {
            PictureResources.isInline(picture) -> PictureResources.writeInline(picture, part)
            // A machine that will not sign it cannot reach the host: the phone tries the address itself, as T3 does.
            media != null -> withTimeoutOrNull(PATIENCE) { ports.fetch(environmentId, media, part) } == true || ports.web(web, part)
            web != null -> ports.web(web, part)
            resource != null -> withTimeoutOrNull(PATIENCE) { ports.fetch(environmentId, resource, part) } == true
            else -> uploaded(environmentId, picture, part)
        }
        (isThere && part.renameTo(file)).also { if (!it) part.delete() else trim() }
    }

    private suspend fun uploaded(environmentId: String, picture: AttachmentMark, part: File): Boolean = ownCopy(picture, part) ||
        withTimeoutOrNull(PATIENCE) {
            suspendCancellableCoroutine { waiting ->
                fun answer(ok: Boolean) {
                    if (waiting.isActive) waiting.resume(ok)
                }
                ports.on(environmentId, { answer(false) }) { machine ->
                    val uploads = machine.wires.uploads
                    if (uploads == null || !machine.isOnline) answer(false)
                    else {
                        val job = uploads.download(picture.id, picture.name, part) { answer(it) }
                        waiting.invokeOnCancellation { machine.post { job.cancel() } }
                    }
                }
            }
        } == true

    private fun ownCopy(picture: AttachmentMark, part: File): Boolean = try {
        ports.own(picture.id)?.copyTo(part) != null
    } catch (_: IOException) {
        part.delete()
        false
    }

    /** The oldest go. */
    private fun trim() {
        val all = ports.folder.walk().filter { it.isFile }.sortedByDescending { it.lastModified() }.toList()
        var bytes = 0L
        for (file in all) {
            bytes += file.length()
            if (bytes > MOST_DISK) file.delete()
        }
    }

    fun size(): Long = ports.folder.walk().filter { it.isFile }.sumOf { it.length() } + videos.size()

    fun clear() {
        ports.folder.deleteRecursively()
        videos.clear()
        synchronized(memory) {
            memory.clear()
            memory.bytes = 0
        }
    }

    /** The machine is taken off the phone. */
    fun forget(environmentId: String) {
        folderOf(environmentId).deleteRecursively()
        videos.forget(environmentId)
    }

    private fun folderOf(environmentId: String) = File(ports.folder, hashOf(environmentId))

    private fun fileOf(environmentId: String, picture: AttachmentMark) = File(folderOf(environmentId), hashOf(picture.id))

    /** The copy this phone sent it from, or where it is once it was fetched. Not on the main thread. */
    private fun placeOf(environmentId: String, picture: AttachmentMark): File =
        picture.sent?.let { File(folderOf(environmentId), hashOf(it)) }?.takeIf { it.exists() } ?: fileOf(environmentId, picture)

    private fun key(environmentId: String, picture: AttachmentMark, side: Int) = "$environmentId/${picture.sent ?: PictureResources.keyOf(picture)}/$side"

    private companion object {
        const val MOST_MEMORY = 32 shl 20
        const val MOST_DISK = 100L shl 20

        /** For all of it: what does not move any more ends much earlier (the asset limits of :data:net). */
        const val PATIENCE = 600_000L
        const val FIRST_PAUSE = 2_000L
        const val MOST_TRIES = 8
    }
}

/** SVG is drawn by [SvgRaster] at the size T3 shows it, within the same bounds; the rest by the platform. */
internal fun decodePicture(file: File, side: Int): ImageBitmap? = try {
    if (isSvg(file)) SvgRaster.decode(file, side, LARGEST)?.asImageBitmap()
    else ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
        // A tile is filled, a page is fitted: both are sharp when the shorter side is as long as asked, and none is larger than a texture may be.
        val scale = minOf(side.toFloat() / minOf(info.size.width, info.size.height), LARGEST / maxOf(info.size.width, info.size.height))
        if (scale < 1) decoder.setTargetSize(maxOf(1, (info.size.width * scale).toInt()), maxOf(1, (info.size.height * scale).toInt()))
    }.asImageBitmap()
} catch (_: Exception) {
    null
}

private fun isSvg(file: File): Boolean {
    val head = ByteArray(SNIFF)
    val n = file.inputStream().use { it.read(head) }
    return n > 0 && SvgSize.looksLikeSvg(head.copyOf(n))
}

private const val LARGEST = 4096f
private const val SNIFF = 1024
