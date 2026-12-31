// The calls are those of T3's client: packages/client-runtime/src/state/attachments.ts and packages/contracts/src/assets.ts at
// 58a4e59 (MIT, see NOTICE).
package dev.terncode.net

import dev.terncode.sync.Cancellable
import java.io.File
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody
import okio.BufferedSink
import okio.source

/** A file to go along with a message. [mime] as the machine is told. */
class Upload(val file: File, val name: String, val mime: String, val isImage: Boolean)

sealed interface Uploaded {
    class Done(val attachmentId: String) : Uploaded

    /** The machine does not want it: trying again is no use. [why] in two or three words. */
    data class Refused(val why: String) : Uploaded

    /** It did not work this time. */
    data object Failed : Uploaded
}

/** What a machine keeps for messages that are still to be sent. On the sync thread, and answers on it. */
interface MachineUploads {
    /** [progress]: how much of a hundred has left the phone; any thread. Let go of, the machine is told to forget it. */
    fun upload(upload: Upload, progress: (Int) -> Unit, done: (Uploaded) -> Unit): Cancellable

    /** It will not be sent. Without an answer. */
    fun release(attachmentId: String)

    /** The way to the machine is not its own any more: what is under way ends as failed. */
    fun stop()

    /** What a message took along, into a file that is whole when the answer is true. */
    fun download(attachmentId: String, name: String, into: File, done: (Boolean) -> Unit): Cancellable
}

internal object AssetPath {
    private val PATH = Regex("/api/assets/(?!\\.{1,2}/)[A-Za-z0-9_.-]{1,3500}/(?!(?:\\.|%2[eE]){1,2}$)[^/\\\\?#\\s]{1,1000}")

    /** Null for what does not lead where assets are. */
    fun of(path: String?): String? = path?.takeIf { PATH.matches(it) }
}

internal class UploadSlot(val attachmentId: String, val path: String) {
    companion object {
        private val ID = Regex("[A-Za-z0-9_-]{1,128}")
        private val PATH = Regex("/api/attachments/upload/(?!\\.{1,2}$)[A-Za-z0-9_.-]{1,4000}")

        /** Null for what does not lead where uploads go. */
        fun of(attachmentId: String?, path: String?): UploadSlot? =
            if (attachmentId != null && path != null && ID.matches(attachmentId) && PATH.matches(path)) UploadSlot(attachmentId, path) else null
    }
}

/** As long as it was when it was announced, once, and told how far it is. */
internal class FileBody(private val file: File, mime: String, private val progress: (Int) -> Unit) : RequestBody() {
    private val type: MediaType? = mime.toMediaTypeOrNull()
    private val size = file.length()

    override fun contentType() = type

    override fun contentLength() = size

    override fun isOneShot() = true

    override fun writeTo(sink: BufferedSink) {
        var sent = 0L
        var told = -1
        file.source().use { from ->
            while (sent < size) {
                val n = from.read(sink.buffer, minOf(PART, size - sent))
                if (n < 0) break
                sent += n
                sink.emitCompleteSegments()
                val now = (sent * 100 / maxOf(1, size)).toInt()
                if (now != told) progress(now)
                told = now
            }
        }
    }

    private companion object {
        const val PART = 16L * 1024
    }
}
