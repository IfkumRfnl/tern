package dev.terncode.markdown

/*
 * Ported from T3 Code at 2fe9f932 (MIT, see NOTICE): `classifyMarkdownImageSource` and its helpers in
 * packages/shared/src/markdownLinks.ts and path.ts, `resolveMediaSource` in packages/client-runtime/src/mediaSource.ts,
 * and the extension tables of packages/shared/src/mediaPreview.ts and video.ts.
 */

/** A picture or a video that `![](src)` names. [name]: what it is called; [fragment]: the `#…` of the source. */
sealed class MediaSource(val video: Boolean, val mime: String, val name: String, val fragment: String) {
    /** On the web, or in the source itself (`data:`): shown as it is, never through the machine. */
    class Direct(val uri: String, video: Boolean, mime: String, name: String, fragment: String) : MediaSource(video, mime, name, fragment)

    /** A file of the machine: [relative] when it was written relative to the workspace, so only that machine's file is meant. */
    class Host(val path: String, val relative: Boolean, video: Boolean, mime: String, name: String, fragment: String) : MediaSource(video, mime, name, fragment)
}

object MediaSources {
    /** `resolveMediaSource`: null for what is no picture or video, or may not be loaded. [embed]: written as `![]()`, which may name an address without an extension. */
    fun resolve(source: String, root: String?, embed: Boolean = true): MediaSource? {
        val classified = classify(source, root) ?: return null
        val direct = classified as? Classified.Direct
        val path = if (direct != null) splitSearchAndHash(direct.uri).first else POSITION.replace((classified as Classified.File).path, "")
        val base = if (path.startsWith("data:", ignoreCase = true)) "" else basename(path)
        val detected = if (direct != null) mimeOf(direct.uri) else base.lastIndexOf('.').takeIf { it >= 0 }?.let { mimeOfExtension(base.substring(it)) ?: audioOfExtension(base.substring(it)) }
        val mime = detected ?: if (embed) "image/*" else return null
        if (mime.startsWith("audio/")) return null
        val video = mime.startsWith("video/")
        val fragment = splitSearchAndHash(destination(source)).second
        if (direct != null) {
            val name = if (base.isEmpty()) "" else decode(base)
            return MediaSource.Direct(direct.uri, video, mime, name.ifEmpty { if (video) "video" else "image" }, fragment)
        }
        val file = classified as Classified.File
        return MediaSource.Host(path, file.relative, video, mime, base.ifEmpty { if (video) "video" else "image" }, fragment)
    }

    /**
     * `resolveMarkdownImageDisplaySize` (apps/mobile/src/features/threads/markdownImageSize.ts): never larger than the
     * picture, the room, or 480 by 480. Sizes in the same unit; null for what has no size.
     */
    fun displaySize(width: Float, height: Float, room: Float): Pair<Float, Float>? {
        if (!(width > 0f && height > 0f && room > 0f) || width.isInfinite() || height.isInfinite() || room.isInfinite()) return null
        val scale = minOf(1f, room / width, MOST_SIDE / width, MOST_SIDE / height)
        return width * scale to height * scale
    }

    /** `MARKDOWN_IMAGE_MAX_WIDTH`, and the height's. */
    const val MOST_SIDE = 480f

    /** `classifyMarkdownImageSource`: host paths are the machine's and go through it; null for what is blocked. */
    internal fun classify(value: String?, root: String?): Classified? {
        if (value == null) return null
        val source = destination(value)
        if (source.isEmpty() || source.startsWith("#") || source.startsWith("?")) return null
        if (DIRECT.containsMatchIn(source)) return Classified.Direct(source)
        val isFile = source.startsWith("file:", ignoreCase = true)
        val path = hostPath(source) ?: return null
        if (isFile) return hostFile(path, root)
        if (path.isEmpty()) return null
        if (path.startsWith("/") || isWindowsAbsolute(path)) return hostFile(path, root)
        if (SCHEME.containsMatchIn(path) || path.startsWith("~/") || path.startsWith("~\\")) return null
        if (root.isNullOrEmpty()) return null
        return Classified.File(joinWorkspace(root, path), relative = true)
    }

    internal sealed interface Classified {
        data class Direct(val uri: String) : Classified
        data class File(val path: String, val relative: Boolean = false) : Classified
    }

    /** Rendering is not a click, so a network path loads only from the project's own share (Windows would sign in to that host). */
    private fun hostFile(path: String, root: String?): Classified? =
        if (isNetwork(path) && workspaceRelative(path, root) == null) null else Classified.File(path)

    /** `normalizeMarkdownLinkDestination`. */
    private fun destination(value: String): String {
        val trimmed = value.trim(' ', '\t', '\r', '\n')
        return if (trimmed.length >= 2 && trimmed.startsWith("<") && trimmed.endsWith(">")) trimmed.substring(1, trimmed.length - 1) else trimmed
    }

    private fun splitSearchAndHash(value: String): Pair<String, String> {
        val hash = value.indexOf('#')
        val path = if (hash >= 0) value.substring(0, hash) else value
        val query = path.indexOf('?')
        return (if (query >= 0) path.substring(0, query) else path) to (if (hash >= 0) value.substring(hash) else "")
    }

    /** `markdownDestinationHostPath`. */
    private fun hostPath(source: String): String? {
        if (source.startsWith("file:", ignoreCase = true)) return fileUrlPath(source)?.let { unslashDrive(decode(it)) }
        return unslashDrive(decode(splitSearchAndHash(source).first))
    }

    /** `parseFileUrlHref`: a host other than this one names a share. */
    private fun fileUrlPath(href: String): String? {
        var rest = href.substring(5).substringBefore('#').substringBefore('?')
        var host = ""
        if (rest.startsWith("//")) {
            val end = rest.indexOf('/', 2).let { if (it < 0) rest.length else it }
            host = rest.substring(2, end).lowercase()
            rest = rest.substring(end)
        }
        if (host.any { it == '\\' || it == ' ' }) return null
        val path = if (host.isNotEmpty() && host != "localhost") "\\\\" + host + rest.replace('/', '\\') else rest
        return path.ifEmpty { null }?.let(::unslashDrive)
    }

    /** `safeDecodeURIComponent`: percent escapes as UTF-8; what does not decode stays as it is. */
    fun decode(value: String): String {
        if ('%' !in value) return value
        val out = java.io.ByteArrayOutputStream(value.length)
        var i = 0
        while (i < value.length) {
            if (value[i] == '%') {
                if (i + 2 >= value.length) return value
                val byte = value.substring(i + 1, i + 3).toIntOrNull(16)?.takeIf { value[i + 1] != '+' && value[i + 1] != '-' } ?: return value
                out.write(byte)
                i += 3
            } else {
                val end = value.indexOf('%', i).let { if (it < 0) value.length else it }
                out.write(value.substring(i, end).toByteArray(Charsets.UTF_8))
                i = end
            }
        }
        return try {
            Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(out.toByteArray())).toString()
        } catch (_: java.nio.charset.CharacterCodingException) {
            value
        }
    }

    private fun unslashDrive(path: String) = if (SLASHED_DRIVE.containsMatchIn(path)) path.substring(1) else path

    private fun isNetwork(path: String) = path.length >= 2 && (path[0] == '/' || path[0] == '\\') && (path[1] == '/' || path[1] == '\\')

    private fun isWindowsAbsolute(path: String) = path.startsWith("\\\\") || DRIVE.containsMatchIn(path)

    // A POSIX filename may contain a backslash, so only Windows roots treat it as a separator.
    private fun joinWorkspace(root: String, relative: String): String {
        if (!isWindowsAbsolute(root)) return root.trimEnd('/') + "/" + relative.trimStart('/')
        return root.trimEnd('\\', '/') + "\\" + relative.replace('/', '\\').trimStart('\\')
    }

    /** `workspaceRelativeFilePath`: null when [path] is not inside [root]. */
    private fun workspaceRelative(path: String, root: String?): String? {
        if (root.isNullOrEmpty()) return null
        val caseless = isWindowsAbsolute(unslashDrive(root)) || (isNetwork(root) && path.startsWith("\\\\"))
        val p = if (caseless) unslashDrive(path.replace('\\', '/')) else path
        val r = (if (caseless) unslashDrive(root.replace('\\', '/')) else root).trimEnd('/')
        val pc = if (caseless) p.lowercase() else p
        val rc = if (caseless) r.lowercase() else r
        if (pc.trimEnd('/') == rc) return "."
        if (!pc.startsWith("$rc/")) return null
        val relative = p.substring(r.length + 1).trimStart('/')
        var depth = 0
        for (segment in relative.split('/')) {
            if (segment == "..") depth-- else if (segment.isNotEmpty() && segment != ".") depth++
            if (depth < 0) return null
        }
        return relative
    }

    /** `fileBasename`. */
    private fun basename(path: String): String {
        val posix = path.startsWith("/") && !isNetwork(path) && !SLASHED_DRIVE.containsMatchIn(path)
        val trimmed = if (posix) path.trimEnd('/') else path.trimEnd('/', '\\')
        if (trimmed.isEmpty()) return path
        val at = if (posix) trimmed.lastIndexOf('/') else maxOf(trimmed.lastIndexOf('/'), trimmed.lastIndexOf('\\'))
        return if (at >= 0) trimmed.substring(at + 1) else trimmed
    }

    /** `mediaMimeType` of an authored address. */
    private fun mimeOf(source: String): String? {
        DATA_TYPE.find(source)?.let { return it.groupValues[1].lowercase() }
        var path = source.split('?', '#', limit = 2)[0]
        if (URLISH.containsMatchIn(source)) path = urlPath(source) ?: return null
        val base = decode(path).split('/', '\\').last()
        val dot = base.lastIndexOf('.')
        return if (dot < 0) null else mimeOfExtension(base.substring(dot)) ?: audioOfExtension(base.substring(dot))
    }

    /** The path of `https://h/p?q#f`, `//h/p` or `file:///p`, still encoded. */
    private fun urlPath(source: String): String? {
        val rest = source.substringAfter(':', source).let { if (source.startsWith("//")) source else it }
        val afterHost = if (rest.startsWith("//")) rest.substring(2).let { r -> r.indexOfAny(charArrayOf('/', '?', '#')).let { if (it < 0) "" else r.substring(it) } } else rest
        return splitSearchAndHash(afterHost).first.ifEmpty { "/" }
    }

    fun mimeOfExtension(extension: String): String? {
        if (!EXTENSION.matches(extension)) return null
        val e = extension.lowercase()
        return IMAGES[e] ?: VIDEOS[e.substring(1)]
    }

    private fun audioOfExtension(extension: String): String? = if (AUDIO_EXTENSION.matches(extension)) AUDIO[extension.lowercase()] else null

    private val DIRECT = Regex("^(?:https?:|data:|blob:|//)", RegexOption.IGNORE_CASE)
    private val SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")
    private val SLASHED_DRIVE = Regex("^/[A-Za-z]:[\\\\/]")
    private val DRIVE = Regex("^[a-zA-Z]:([/\\\\]|$)")
    private val POSITION = Regex(":\\d+(?::\\d+|-\\d+)?$")
    private val DATA_TYPE = Regex("^data:((?:image|video|audio)/[\\w.+-]+)[;,]", RegexOption.IGNORE_CASE)
    private val URLISH = Regex("^(?:https?:|file:|//)", RegexOption.IGNORE_CASE)
    private val EXTENSION = Regex("^\\.[a-z0-9]+$", RegexOption.IGNORE_CASE)
    private val AUDIO_EXTENSION = Regex("^\\.[a-z0-9-]+$", RegexOption.IGNORE_CASE)
    private val IMAGES = mapOf(
        ".avif" to "image/avif", ".bmp" to "image/bmp", ".heic" to "image/heic", ".heif" to "image/heif", ".gif" to "image/gif",
        ".ico" to "image/x-icon", ".jpeg" to "image/jpeg", ".jpg" to "image/jpeg", ".png" to "image/png", ".svg" to "image/svg+xml",
        ".tif" to "image/tiff", ".tiff" to "image/tiff", ".webp" to "image/webp",
    )
    private val VIDEOS = mapOf(
        "avi" to "video/x-msvideo", "m4v" to "video/mp4", "mkv" to "video/x-matroska", "mov" to "video/quicktime",
        "mp4" to "video/mp4", "ogv" to "video/ogg", "webm" to "video/webm",
    )
    private val AUDIO = mapOf(
        ".mp3" to "audio/mpeg", ".wav" to "audio/wav", ".ogg" to "audio/ogg", ".oga" to "audio/ogg", ".flac" to "audio/flac",
        ".aac" to "audio/aac", ".m4a" to "audio/mp4", ".opus" to "audio/ogg", ".aiff" to "audio/aiff", ".webm-audio" to "audio/webm", ".weba" to "audio/webm",
    )
}
