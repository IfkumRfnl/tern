// `viewedImagePreviewPath` and `isWorkspaceImagePreviewPath` are ported from T3 Code packages/shared/src/mediaPreview.ts at
// a6a6e3ce, and `workEntryViewedImagePath` from packages/client-runtime/src/work-log/presentation.ts at 2fe9f932 (MIT, see
// NOTICE).
package dev.terncode.protocol.model

/** A tool that opened a picture of the workspace names it; the machine no longer sends its bytes, so it is loaded from the path. */
object ViewedImages {
    private val EXTENSIONS = listOf(
        ".avif", ".bmp", ".gif", ".ico", ".heic", ".heif", ".jpeg", ".jpg", ".png", ".svg", ".tif", ".tiff", ".webp",
    )
    private val OTHER_SCHEME = Regex("^(?!file:)[a-z][a-z\\d+.-]+://", RegexOption.IGNORE_CASE)

    fun isImagePath(path: String): Boolean = path.lowercase().let { p -> EXTENSIONS.any { p.endsWith(it) } }

    /** The path the picture loads from, when it can be: trimmed, as T3 has it; null for none. */
    fun previewPath(path: String?): String? {
        val trimmed = path?.trim().orEmpty()
        val fits = trimmed.length <= MOST && trimmed.none { it == '\r' || it == '\n' } && !OTHER_SCHEME.containsMatchIn(trimmed)
        return if (fits && isImagePath(trimmed)) trimmed else null
    }

    /** Null while the call runs or when it failed: the file may not be there yet, and a tile that failed is not asked again. */
    fun of(item: DynamicToolItem): String? =
        if (item.status in NOT_YET) null else previewPath(item.viewedImagePath)

    private val NOT_YET = setOf(ItemStatus.Failed, ItemStatus.Pending, ItemStatus.Running, ItemStatus.Waiting)
    private const val MOST = 4096
}
