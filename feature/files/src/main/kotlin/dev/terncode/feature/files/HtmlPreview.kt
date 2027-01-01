// What an HTML file's preview may load, as T3 Code serves it: apps/mobile/src/features/files/WorkspaceFileWebPreview.tsx
// (the file at its own address, so its styles, pictures and links resolve beside it) and
// apps/server/src/assets/AssetAccess.ts (`resolveCanonicalWorkspaceFile`, `isPreviewDependencyPath`, `PREVIEW_ASSET_EXTENSIONS`:
// only below the page's folder, no hidden part, only such kinds) at 7a93e6fa (MIT, see NOTICE).
package dev.terncode.feature.files

import java.net.URI
import java.net.URISyntaxException

/**
 * The page stands at `https://`[HOST] plus its path in the workspace, an address that is nowhere on any network
 * (`.invalid`); what it asks for there is answered by the app: a workspace file through the machine when [served] allows it.
 * Anything else comes from the web, as in T3, and its scripts run without an origin of their own ([RULES]).
 */
internal object HtmlPreview {
    const val HOST = "workspace.tern.invalid"

    /** Where the page at [page] (relative to the workspace, with `/`) stands. */
    fun baseOf(page: String): String = URI("https", HOST, "/$page", null).toASCIIString()

    /**
     * The workspace file that a request of the page at [page] may load: below the page's folder, no hidden part, and of a kind
     * that T3 serves; null for anything else, any other address among them.
     */
    fun served(page: String, url: String): String? {
        val path = workspacePath(url) ?: return null
        val folder = page.split('/').dropLast(1)
        val parts = path.split('/')
        if (parts.size <= folder.size || parts.subList(0, folder.size) != folder) return null
        val below = parts.drop(folder.size)
        if (below.any { it.isEmpty() || it.startsWith(".") }) return null
        return path.takeIf { extensionOf(it) in KINDS }
    }

    /** Whether [url] is at the page's own place, where only the app answers. */
    fun isOwn(url: String): Boolean = parse(url)?.host == HOST

    /** What another page of the preview is: it opens in place, as in T3. */
    fun isPage(path: String): Boolean = extensionOf(path) in setOf("html", "htm")

    /** Where a link leads. */
    sealed interface Link {
        /** A file of the workspace, relative to it, and what follows `#`. */
        data class File(val path: String, val fragment: String) : Link

        /** An address elsewhere: http(s) or mail. */
        data class Web(val address: String) : Link
    }

    fun linkOf(url: String): Link? {
        val uri = parse(url) ?: return null
        workspacePath(url)?.let { return Link.File(it, uri.rawFragment.orEmpty()) }
        return when (uri.scheme?.lowercase()) {
            "https", "http", "mailto" -> Link.Web(url)
            else -> null
        }
    }

    fun typeOf(path: String): String = when (extensionOf(path)) {
        "css" -> "text/css"
        "html", "htm" -> "text/html"
        "svg" -> "image/svg+xml"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "avif" -> "image/avif"
        "ico" -> "image/x-icon"
        "otf" -> "font/otf"
        "ttf" -> "font/ttf"
        "woff" -> "font/woff"
        "woff2" -> "font/woff2"
        "js", "mjs" -> "text/javascript"
        "pdf" -> "application/pdf"
        "m4v", "mp4" -> "video/mp4"
        "ogv" -> "video/ogg"
        "webm" -> "video/webm"
        "aac" -> "audio/aac"
        "flac" -> "audio/flac"
        "m4a" -> "audio/mp4"
        "mp3" -> "audio/mpeg"
        "oga", "ogg", "opus" -> "audio/ogg"
        "wav" -> "audio/wav"
        else -> "application/octet-stream"
    }

    fun isText(path: String): Boolean = extensionOf(path) in setOf("css", "html", "htm", "svg", "js", "mjs")

    /** The decoded path of an address of the page's own place; null for any other. */
    private fun workspacePath(url: String): String? {
        val uri = parse(url) ?: return null
        if (uri.scheme != "https" || uri.host != HOST || uri.rawUserInfo != null || uri.port != -1) return null
        val path = uri.path?.removePrefix("/") ?: return null
        if (path.isEmpty() || '\\' in path || '\u0000' in path || path.split('/').any { it == ".." || it == "." }) return null
        return path
    }

    private fun parse(url: String): URI? = try {
        URI(url)
    } catch (_: URISyntaxException) {
        null
    }

    private fun extensionOf(path: String) = path.substringAfterLast('/').substringAfterLast('.', "").lowercase()

    /** T3's `PREVIEW_ASSET_EXTENSIONS`. */
    private val KINDS = setOf(
        "html", "htm", "pdf", "css", "js", "mjs", "svg", "png", "jpg", "jpeg", "gif", "webp", "avif", "ico", "otf", "ttf", "woff", "woff2",
        "m4v", "mp4", "ogv", "webm", "aac", "flac", "m4a", "mp3", "oga", "ogg", "opus", "wav",
    )

    /** What T3's server sends along with [path]: its pages have scripts, but no origin. */
    fun rules(path: String): Map<String, String> = when (extensionOf(path)) {
        "html", "htm" -> mapOf("Content-Security-Policy" to "sandbox allow-scripts allow-forms allow-popups allow-downloads", "Cache-Control" to "no-store")
        "svg" -> mapOf("Content-Security-Policy" to "default-src 'none'; style-src 'unsafe-inline'; sandbox", "Access-Control-Allow-Origin" to "*")
        else -> mapOf("Access-Control-Allow-Origin" to "*")
    }
}
