// What an HTML file's preview may load, as T3 Code serves it: apps/mobile/src/features/files/WorkspaceFileWebPreview.tsx
// (the file at its own address, so its styles, pictures and links resolve beside it) and
// apps/server/src/assets/AssetAccess.ts (`resolveCanonicalWorkspaceFile`, `isPreviewDependencyPath`, `PREVIEW_ASSET_EXTENSIONS`:
// only below the page's folder, no hidden part, only such kinds) at 678a906e (MIT, see NOTICE). Scripts stay off here.
package dev.terncode.feature.files

import java.net.URI
import java.net.URISyntaxException

/**
 * The page stands at `https://`[HOST] plus its path in the workspace, an address that is nowhere on any network
 * (`.invalid`); every request it makes is answered by the app: a workspace file through the machine when [served] allows
 * it, else nothing.
 */
internal object HtmlPreview {
    const val HOST = "workspace.tern.invalid"

    /** Where the page at [page] (relative to the workspace, with `/`) stands. */
    fun baseOf(page: String): String = URI("https", HOST, "/$page", null).toASCIIString()

    /**
     * The workspace file that a request of the page at [page] may load: below the page's folder, no hidden part, and a style,
     * picture, font or page, never a script; null for anything else, any other address among them.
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

    /** Where a tapped link leads. */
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
        else -> "application/octet-stream"
    }

    fun isText(path: String): Boolean = extensionOf(path) in setOf("css", "html", "htm", "svg")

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

    /** T3's `PREVIEW_ASSET_EXTENSIONS` without scripts, videos and sounds. */
    private val KINDS = setOf("html", "htm", "css", "svg", "png", "jpg", "jpeg", "gif", "webp", "avif", "ico", "otf", "ttf", "woff", "woff2")
}
