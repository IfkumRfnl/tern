// Videos of messages come to the phone as T3 Code asks for them: apps/mobile/src/lib/videoPreviewSource.ts
// (attachmentVideoPreviewSource: an `attachment` resource with its file name and type; a markdown video's `media-file`),
// apps/mobile/src/lib/videoThumbnails.ts (one first frame at a time, at most 480 by 480, the last 32 kept) and
// apps/mobile/src/components/VideoThumbnailImage.tsx (a frame is read only while the screen is shown) at 2fe9f932 (MIT,
// see NOTICE).
package dev.terncode.live

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import androidx.compose.ui.graphics.ImageBitmap
import dev.terncode.calls.RemoteFile
import dev.terncode.feature.thread.view.AttachmentMark
import dev.terncode.feature.thread.view.PictureMarks
import dev.terncode.feature.thread.view.PictureSource
import dev.terncode.feature.thread.view.AudioMarks
import dev.terncode.feature.thread.view.StreamSource
import dev.terncode.feature.thread.view.VideoMarks
import dev.terncode.feature.thread.view.VideoStream
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * [file]: one of the machine's (`assets.createUrl`), which is called [name]. [web]: a video written at an address on the web,
 * through the guarded [WebFetch], never through the machine, if it has no more than so many bytes; [part]: the same from a place
 * on, as it comes. [frame]: writes the first frame of a video as a picture, false when
 * there is none. [decode]: a written frame, for the screen. [most]: bytes the copies on the phone may take.
 */
internal class VideoPorts(
    val folder: File,
    val file: (environmentId: String, resource: JsonObject) -> RemoteFile,
    val name: (environmentId: String) -> String = { "The machine" },
    val web: (url: String, into: File, most: Long) -> Boolean = { url, into, most -> WebFetch.Web.into(url, into, most, plain = true, video = true) },
    val part: (url: String, from: Long) -> WebFetch.Fetched? = WebFetch.Web::video,
    val frameOf: (VideoStream.Bytes, into: File) -> Boolean = { bytes, into -> StreamSource(bytes).use { source -> writeFrame(into) { it.setDataSource(source) } } },
    val frame: (video: File, into: File) -> Boolean = ::writeFirstFrame,
    val decode: (File) -> ImageBitmap? = { decodePicture(it, VideoDesk.SIDE) },
    val most: Long = VideoDesk.MOST_DISK,
)

/**
 * The videos of messages. One of the machine's is played as it comes, as T3 plays it, however large it is; a small one on the web
 * is fetched once into a copy on the phone that has a bound. Their first frames are kept beside those.
 */
internal class VideoDesk(private val ports: VideoPorts) {
    private val memory = object : LinkedHashMap<String, ImageBitmap>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?) = size > MOST_POSTERS
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val fetching = ConcurrentHashMap<Pair<File, Long>, Deferred<Boolean>>()
    private val turns = Semaphore(2)

    /** T3 reads one first frame at a time; one whose reader has gone before its turn is not read. */
    private val frames = Semaphore(1)

    fun poster(environmentId: String, video: AttachmentMark): ImageBitmap? = synchronized(memory) { memory[keyOf(environmentId, video)] }

    /** Of the video only what its first frame needs is read, as T3 reads the head of it; the frame is kept, so that happens once. */
    suspend fun loadPoster(environmentId: String, video: AttachmentMark, forge: ForgePlace? = null): ImageBitmap? {
        poster(environmentId, video)?.let { return it }
        val kept = File(folderOf(environmentId), hashOf(video.id) + ".poster")
        val bitmap = frames.withPermit {
            poster(environmentId, video)?.let { return it }
            withContext(Dispatchers.IO) { kept.takeIf { it.exists() }?.let(ports.decode) }
                ?: file(environmentId, video, forge)?.let { withContext(Dispatchers.IO) { if (ports.frame(it, kept)) ports.decode(kept) else null } }
                ?: stream(environmentId, video, forge)?.let { withContext(Dispatchers.IO) { if (ports.frameOf(it.open(), kept)) ports.decode(kept) else null } }
        } ?: return null
        synchronized(memory) { memory[keyOf(environmentId, video)] = bitmap }
        return bitmap
    }

    /** What [file] does not bring, played as it comes: all of the machine's, and one on the web that is too large to be kept only to be seen. */
    fun stream(environmentId: String, video: AttachmentMark, forge: ForgePlace? = null): VideoStream? {
        val beside = PictureResources.webOf(video)?.let { url -> { from: Long -> ports.part(url, from) } }
        val resource = resourceOf(video, forge) ?: return beside?.let { VideoStream { WebStream(it) } }
        return VideoStream { WebStream.ofMachine(ports.file(environmentId, resource), { ports.name(environmentId) }, beside) }
    }

    /** All of one on the web, to be saved or shared: also a large one, as far as the phone has room for it twice. */
    suspend fun whole(environmentId: String, video: AttachmentMark): File? =
        file(environmentId, video, null, withContext(Dispatchers.IO) { ports.folder.mkdirs(); maxOf(MOST_WEB, minOf(MOST_WHOLE, ports.folder.usableSpace / 3)) })

    /** The video on the phone. One on the web is fetched when it is not there yet; null when it does not come, is larger than [most], or is the machine's. [forge]: as of a picture ([PictureDesk.of]). */
    suspend fun file(environmentId: String, video: AttachmentMark, forge: ForgePlace? = null, most: Long = MOST_WEB): File? {
        val file = File(folderOf(environmentId), hashOf(video.id) + extensionOf(video))
        if (withContext(Dispatchers.IO) { file.exists().also { if (it) file.setLastModified(System.currentTimeMillis()) } }) return file
        val url = PictureResources.webOf(video)
        return if (url != null && resourceOf(video, forge) == null && fetch(url, file, most)) file else null
    }

    /** Once, however many ask, and to its end also when they have gone. */
    private suspend fun fetch(url: String, file: File, most: Long): Boolean = fetching.computeIfAbsent(file to most) {
        scope.async {
            try {
                fetchNow(url, file, most)
            } finally {
                fetching.remove(file to most)
            }
        }
    }.await()

    private suspend fun fetchNow(url: String, file: File, most: Long): Boolean = turns.withPermit {
        file.parentFile?.mkdirs()
        val part = File(file.path + ".${UUID.randomUUID()}$PART")
        (ports.web(url, part, most) && part.renameTo(file)).also { if (!it) part.delete() else trim(file) }
    }

    /** The oldest go when there is more than [VideoPorts.most]; the one just fetched and those being fetched stay. */
    private fun trim(keep: File) {
        var bytes = 0L
        for (file in ports.folder.walk().filter { it.isFile && !it.name.endsWith(PART) }.sortedByDescending { it.lastModified() }.toList()) {
            bytes += file.length()
            if (bytes > ports.most && file != keep) file.delete()
        }
    }

    fun size(): Long = ports.folder.walk().filter { it.isFile }.sumOf { it.length() }

    fun clear() {
        ports.folder.deleteRecursively()
        synchronized(memory) { memory.clear() }
    }

    fun forget(environmentId: String) {
        folderOf(environmentId).deleteRecursively()
    }

    private fun folderOf(environmentId: String) = File(ports.folder, hashOf(environmentId))

    private fun keyOf(environmentId: String, video: AttachmentMark) = "$environmentId/${PictureResources.keyOf(video)}"

    private fun extensionOf(video: AttachmentMark): String = video.name.substringAfterLast('.', "").lowercase().takeIf { VideoMarks.typeOf(video.name) != null || AudioMarks.typeOf(video.name) != null }?.let { ".$it" }.orEmpty()

    companion object {
        /** The longer side of a first frame, as T3's. */
        const val SIDE = 480
        const val MOST_DISK = 256L shl 20

        /** A video on the web that is kept to be played. A larger one is streamed. */
        const val MOST_WEB = 25L shl 20

        /** One that is saved or shared. */
        const val MOST_WHOLE = 1L shl 30
        private const val MOST_POSTERS = 32
        private const val PART = ".part"

        /**
         * What `assets.createUrl` is asked for: an attachment by its id, with its name and type, as T3's
         * `attachmentVideoPreviewSource`; one written in a message as its picture would be. Null for one on the web.
         */
        fun resourceOf(video: AttachmentMark): JsonObject? = when (PictureMarks.sourceOf(video)) {
            null -> buildJsonObject {
                put("_tag", "attachment")
                put("attachmentId", video.id)
                if (video.name.isNotBlank()) put("fileName", video.name.trim().take(MOST_NAME))
                // Audio is fetched the same way, for the thread's small player.
                put("mimeType", AudioMarks.typeOf(video.name) ?: VideoMarks.mimeOf(video))
            }
            is PictureSource.Media, is PictureSource.Folder -> PictureResources.of(video)
            else -> null
        }

        /** The same, and for one on the web that a private repository has what the machine can read there ([ForgeMedia]). Null: only the web has it. */
        fun resourceOf(video: AttachmentMark, forge: ForgePlace?): JsonObject? {
            val url = PictureResources.webOf(video)
            return if (url != null) ForgeMedia.resource(url, forge) else resourceOf(video)
        }

        private const val MOST_NAME = 255
    }
}

/** The first frame by the platform, no larger than T3's poster; nothing is played for it. */
internal fun writeFirstFrame(video: File, into: File): Boolean = writeFrame(into) { it.setDataSource(video.path) }

private fun writeFrame(into: File, open: (MediaMetadataRetriever) -> Unit): Boolean = try {
    MediaMetadataRetriever().use { reader ->
        open(reader)
        val frame = reader.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, VideoDesk.SIDE, VideoDesk.SIDE) ?: return false
        try {
            into.parentFile?.mkdirs()
            into.outputStream().use { frame.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        } finally {
            frame.recycle()
        }
    }
} catch (_: Exception) {
    into.delete()
    false
}
