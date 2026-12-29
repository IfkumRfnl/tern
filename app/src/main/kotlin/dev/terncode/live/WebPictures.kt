package dev.terncode.live

import android.content.Context
import androidx.compose.ui.graphics.ImageBitmap
import dev.terncode.feature.pulls.PullAvatars
import java.io.File
import java.net.URL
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

/**
 * Small pictures from the web that a machine names: the avatars of the people of a pull request, as T3's
 * `PullRequestAvatar` loads them. Pictures written in markdown (`![](https://…)`) come through the same guarded
 * [WebFetch] but are kept with the other pictures of messages ([PictureDesk]), as they may be large.
 * Only https to a named host that is not on this network, no cookies, redirects checked again, a few hundred kilobytes
 * at most, kept on the phone for a while.
 */
internal class WebPictures(
    private val folder: File,
    get: (URL) -> WebFetch.Fetched? = { WebFetch.fetchOnce(it) },
    private val decode: (File, Int) -> ImageBitmap? = ::decodePicture,
    isPublic: (String) -> Boolean = { WebFetch.resolvesPublic(it) },
) : PullAvatars {
    private val web = WebFetch(get, isPublic)
    private val memory = object : LinkedHashMap<String, ImageBitmap>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?) = size > MOST_IN_MEMORY
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val fetching = ConcurrentHashMap<String, Deferred<File?>>()
    private val turns = Semaphore(2)

    override fun ready(url: String, side: Int): ImageBitmap? = synchronized(memory) { memory["$side $url"] }

    override suspend fun load(url: String, side: Int): ImageBitmap? {
        ready(url, side)?.let { return it }
        if (!WebFetch.isAllowed(url)) return null
        val file = fetching.computeIfAbsent(url) {
            scope.async {
                try {
                    turns.withPermit { fileOf(url) }
                } finally {
                    fetching.remove(url)
                }
            }
        }.await() ?: return null
        val bitmap = withContext(Dispatchers.IO) { decode(file, side) } ?: return null
        synchronized(memory) { memory["$side $url"] = bitmap }
        return bitmap
    }

    private fun fileOf(url: String): File? {
        val file = File(folder, hashOf(url))
        if (file.isFile && System.currentTimeMillis() - file.lastModified() < KEPT) return file
        folder.mkdirs()
        val part = File(folder, UUID.randomUUID().toString() + ".part")
        try {
            if (!web.into(url, part, MOST_BYTES) || !part.renameTo(file)) return null
            trim()
            return file
        } finally {
            part.delete()
        }
    }

    private fun trim() {
        var bytes = 0L
        for (file in folder.listFiles().orEmpty().sortedByDescending { it.lastModified() }) {
            bytes += file.length()
            if (bytes > MOST_DISK) file.delete()
        }
    }

    companion object {
        private const val MOST_IN_MEMORY = 64
        private const val MOST_BYTES = 512L shl 10
        private const val MOST_DISK = 16L shl 20
        private const val KEPT = 7 * 86_400_000L

        @Volatile
        private var one: WebPictures? = null

        /** The one of the app, under its cache. */
        fun of(context: Context): WebPictures = one ?: synchronized(this) {
            one ?: WebPictures(File(context.applicationContext.cacheDir, "web")).also { one = it }
        }
    }
}
