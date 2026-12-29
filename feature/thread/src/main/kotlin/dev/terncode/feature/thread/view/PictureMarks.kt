package dev.terncode.feature.thread.view

import dev.terncode.markdown.MediaSource
import dev.terncode.markdown.MediaSources
import java.util.Base64

/**
 * What the machine is asked for to show a picture that is no attachment (T3 `AssetResource`), or, for [Inline], the
 * picture itself. Marks of these load like any attachment's, through [Pictures].
 */
sealed interface PictureSource {
    /** A file of a thread's workspace; [hostOnly]: written relative to the workspace, so only that machine's file is meant. */
    data class Media(val threadId: String, val path: String, val hostOnly: Boolean) : PictureSource

    /** The [index]th picture a tool answered with (`tool-output-image`). */
    data class Output(val threadId: String, val itemId: String, val index: Int) : PictureSource

    /** A file of a folder where no thread works (`draft-workspace-file`). */
    data class Folder(val cwd: String, val path: String) : PictureSource

    /** A `data:` address: the bytes are in it, nothing is fetched. */
    class Inline(val mime: String, val bytes: ByteArray) : PictureSource

    /** The icon of an app of the machine's (`native-app-icon`), by its id or, without one, its name. */
    data class App(val id: String, val name: String) : PictureSource

    /** An address on the web, fetched by the phone through its guarded fetcher, never through the machine. */
    data class Web(val url: String) : PictureSource
}

object PictureMarks {
    private const val SPLIT = '\u0000'
    private const val MEDIA = "media\u0000"
    private const val OUTPUT = "output\u0000"
    private const val FOLDER = "folder\u0000"
    private const val INLINE = "inline\u0000"
    private const val WEB = "web\u0000"
    private const val APP = "app\u0000"

    /** The longest `data:` address that is shown: a picture of about 1.5 MB. Its mark is as long, and marks are keys. */
    const val MOST_INLINE = 2 shl 20

    /** Decoded by the platform, and SVG, which is drawn by AndroidSVG; the rest are not. */
    private val DRAWN = setOf("image/png", "image/jpeg", "image/gif", "image/webp", "image/bmp", "image/heic", "image/heif", "image/avif", "image/x-icon", "image/svg+xml", "image/*")
    private const val SVG_TYPE = "image/svg+xml"

    /** [video]: a video, which is fetched as a picture is and played ([VideoMarks]). */
    fun media(threadId: String, path: String, hostOnly: Boolean = false, video: Boolean = false): AttachmentMark =
        AttachmentMark(MEDIA + threadId + SPLIT + (if (hostOnly) "1" else "0") + path, nameOf(path), image = !video)

    fun output(threadId: String, itemId: String, index: Int): AttachmentMark =
        AttachmentMark(OUTPUT + threadId + SPLIT + itemId + SPLIT + index, "Tool image ${index + 1}", image = true)

    fun folder(cwd: String, path: String): AttachmentMark = AttachmentMark(FOLDER + cwd + SPLIT + path, nameOf(path), image = true)

    fun app(id: String, name: String): AttachmentMark = AttachmentMark(APP + id + SPLIT + name, name.ifEmpty { id }, image = true)

    /** A picture written into its address; null when it is too large, no base64 or percent text, or not a picture this phone draws. */
    fun inline(uri: String, name: String = "image"): AttachmentMark? {
        if (uri.length > MOST_INLINE || !uri.startsWith("data:", ignoreCase = true)) return null
        val comma = uri.indexOf(',').takeIf { it > 0 } ?: return null
        val mime = uri.substring(5, comma).substringBefore(';').trim().lowercase()
        if (mime !in DRAWN || mime == "image/*") return null
        return AttachmentMark(INLINE + uri, name.ifEmpty { "image" }, image = true)
    }

    /**
     * A picture on the web, as T3's `ThreadMarkdownImageView` loads a `Direct` source: `https:`, `http:`, or `//` taken as
     * `https:` (`normalizeNativeMarkdownUrl`). Null for any other address.
     */
    fun web(uri: String, name: String = "image", video: Boolean = false): AttachmentMark? {
        val url = if (uri.startsWith("//")) "https:$uri" else uri
        if (!WEB_ADDRESS.containsMatchIn(url) || url.any { it.isWhitespace() }) return null
        return AttachmentMark(WEB + url, name.ifEmpty { "image" }, image = !video)
    }

    /** `![](href)` that names its picture in the address itself, on the web or in a `data:` one; null for any other. */
    fun ofDirect(href: String): AttachmentMark? {
        val media = MediaSources.resolve(href, null) as? MediaSource.Direct ?: return null
        return if (media.video) null else inline(media.uri, media.name) ?: web(media.uri, media.name)
    }

    /** Written into its address, without reading it. */
    fun isInline(mark: AttachmentMark): Boolean = mark.id.startsWith(INLINE)

    /** What [mark] is; null for an attachment, or one [ViewedPicture] reads. */
    fun sourceOf(mark: AttachmentMark): PictureSource? {
        val id = mark.id
        return when {
            id.startsWith(MEDIA) -> id.substring(MEDIA.length).split(SPLIT, limit = 2).takeIf { it.size == 2 && it[1].isNotEmpty() }?.let { (thread, rest) ->
                PictureSource.Media(thread, rest.substring(1), rest[0] == '1')
            }
            id.startsWith(OUTPUT) -> id.substring(OUTPUT.length).split(SPLIT).takeIf { it.size == 3 }?.let { (thread, item, index) ->
                index.toIntOrNull()?.let { PictureSource.Output(thread, item, it) }
            }
            id.startsWith(FOLDER) -> id.substring(FOLDER.length).split(SPLIT, limit = 2).takeIf { it.size == 2 }?.let { (cwd, path) -> PictureSource.Folder(cwd, path) }
            id.startsWith(INLINE) -> inlineOf(id.substring(INLINE.length))
            id.startsWith(APP) -> id.substring(APP.length).split(SPLIT, limit = 2).takeIf { it.size == 2 }?.let { (app, name) -> PictureSource.App(app, name) }
            id.startsWith(WEB) -> PictureSource.Web(id.substring(WEB.length))
            else -> ViewedPicture.of(mark)?.let { (thread, path) -> PictureSource.Media(thread, path, hostOnly = false) }
        }
    }

    /**
     * The picture `![](href)` in a message of thread [threadId] that works in [root] (T3 `useMarkdownImageSource`), or
     * null: what may not be loaded. One on the web is fetched by the phone. A video's mark is no picture
     * ([AttachmentMark.image] false): T3's `ThreadMarkdownVideo` plays it in its place.
     */
    fun ofMarkdown(href: String, threadId: String, root: String?): AttachmentMark? = when (val media = MediaSources.resolve(href, root?.ifEmpty { null })) {
        null -> null
        is MediaSource.Direct -> if (media.video) web(media.uri, media.name, video = true) else ofDirect(href)
        is MediaSource.Host -> media(threadId, media.path, media.relative, video = media.video)
    }

    /** The same in a file of [folder] that is shown where no thread is, or one of a thread's. */
    fun ofFile(href: String, folder: String, cwd: String, threadId: String?): AttachmentMark? = when (val media = MediaSources.resolve(href, folder.ifEmpty { null })) {
        null -> null
        is MediaSource.Direct -> ofDirect(href)
        is MediaSource.Host -> when {
            media.video -> null
            threadId != null -> media(threadId, media.path, media.relative)
            else -> folder(cwd, media.path)
        }
    }

    private fun inlineOf(uri: String): PictureSource.Inline? {
        val comma = uri.indexOf(',').takeIf { it > 0 } ?: return null
        val head = uri.substring(5, comma)
        val mime = head.substringBefore(';').trim().lowercase()
        val body = uri.substring(comma + 1).substringBefore('#')
        val bytes = try {
            if (head.split(';').any { it.trim().equals("base64", ignoreCase = true) }) Base64.getDecoder().decode(MediaSources.decode(body).filterNot { it.isWhitespace() })
            else MediaSources.decode(body).toByteArray(if (mime == SVG_TYPE) Charsets.UTF_8 else Charsets.ISO_8859_1)
        } catch (_: IllegalArgumentException) {
            return null
        }
        return PictureSource.Inline(mime, bytes)
    }

    private val WEB_ADDRESS = Regex("^https?://[^/?#]", RegexOption.IGNORE_CASE)

    private fun nameOf(path: String) = path.substringAfterLast('/').substringAfterLast('\\').ifEmpty { "image" }
}
