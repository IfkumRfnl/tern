package dev.terncode.live

/** The name a file goes by on the machine: T3 takes 255 characters and no empty one. */
internal object AttachNames {
    const val BYTES = "application/octet-stream"
    private const val LONGEST = 255
    private val ENDINGS = mapOf(
        "image/jpeg" to "jpg", "image/png" to "png", "image/webp" to "webp", "image/gif" to "gif", "image/heic" to "heic",
        "application/pdf" to "pdf", "text/plain" to "txt", "application/json" to "json", "text/csv" to "csv", "application/zip" to "zip",
    )

    fun clean(raw: String, mime: String): String {
        // Only a name: no path, nothing that is not a letter on the screen.
        val name = raw.substringAfterLast('/').substringAfterLast('\\').filter { !it.isISOControl() && it.category != CharCategory.FORMAT }.trim()
        val ending = ENDINGS[mime]
        val whole = when {
            name.isEmpty() -> if (mime.startsWith("image/")) "picture.${ending ?: "img"}" else "file" + (ending?.let { ".$it" } ?: "")
            '.' !in name && ending != null -> "$name.$ending"
            else -> name
        }
        if (whole.length <= LONGEST) return whole
        val end = whole.substringAfterLast('.', "").takeIf { it.length in 1..10 }?.let { ".$it" }.orEmpty()
        return whole.take(LONGEST - end.length).trim() + end
    }
}
