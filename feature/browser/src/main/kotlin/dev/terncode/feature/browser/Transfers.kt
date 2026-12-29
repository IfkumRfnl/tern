// Files between the phone and a page of the machine's browser, after T3 Code packages/client-runtime/src/preview/serverBrowserStream.ts
// (previewStreamUploadUrl, uploadPreviewStreamFiles, previewStreamDownloadUrl) and apps/mobile/src/features/browser/PreviewStreamWebView.tsx
// (sendFilesToPage, offerDownload) at 678a906e. MIT, see NOTICE.
package dev.terncode.feature.browser

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.Immutable
import dev.terncode.calls.Answer
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.trouble
import java.io.File
import java.io.FileOutputStream
import java.net.URLEncoder
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The page's file picker is open: [id] names it at the machine; an empty upload cancels it. */
@Immutable
data class Chooser(val id: String, val multiple: Boolean, val accept: String)

/** A file the page downloaded, kept at the machine for this tab. */
@Immutable
data class Offered(val id: String, val name: String, val size: Long)

/** Under T3's limits: 20 files, 100 MB in all (ServerBrowserStream.ts). */
internal const val MOST_FILES = 20
internal const val MOST_BYTES = 100L * 1024 * 1024

private fun query(vararg pairs: Pair<String, String>) = pairs.joinToString("&") { (k, v) -> "$k=" + URLEncoder.encode(v, "UTF-8") }

/** One `multipart/form-data` body with a `file` part per file; none cancels the picker. */
internal fun multipart(into: File, boundary: String, files: List<Pair<String, File>>, typeOf: (String) -> String) {
    FileOutputStream(into).use { out ->
        for ((name, file) in files) {
            val clean = name.filter { it != '"' && it != '\r' && it != '\n' && it != '\\' }.ifEmpty { "file" }
            out.write("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"$clean\"\r\nContent-Type: ${typeOf(clean)}\r\n\r\n".toByteArray())
            file.inputStream().use { it.copyTo(out) }
            out.write("\r\n".toByteArray())
        }
        out.write("--$boundary--\r\n".toByteArray())
    }
}

/** Sends what was picked (none: the picker is cancelled) to the page. Null when it went, else why not. */
internal suspend fun sendFiles(calls: MachineCalls, context: Context, threadId: String, tabId: String, chooser: Chooser, picked: List<Uri>): String? = withContext(Dispatchers.IO) {
    val folder = File(context.cacheDir, "page-upload-" + UUID.randomUUID())
    try {
        folder.mkdirs()
        val files = ArrayList<Pair<String, File>>()
        var total = 0L
        for ((i, uri) in picked.take(MOST_FILES).withIndex()) {
            val name = nameOf(context, uri) ?: "file"
            val file = File(folder, "$i")
            context.contentResolver.openInputStream(uri)?.use { input -> FileOutputStream(file).use { input.copyTo(it) } } ?: return@withContext "$name could not be read"
            total += file.length()
            if (total > MOST_BYTES) return@withContext "The files are larger than 100 MB together"
            files += name to file
        }
        val boundary = "tern" + UUID.randomUUID().toString().replace("-", "")
        val body = File(folder, "body")
        multipart(body, boundary, files) { n -> android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(n.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream" }
        val path = "api/preview-stream/upload?" + query("threadId" to threadId, "tabId" to tabId, "chooser" to chooser.id)
        when (val answer = calls.upload(path, body, "multipart/form-data; boundary=$boundary")) {
            is Answer.Given -> null
            else -> answer.trouble(calls.name) ?: "The upload was refused."
        }
    } finally {
        folder.deleteRecursively()
    }
}

private fun nameOf(context: Context, uri: Uri): String? = runCatching {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
}.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')

/** The download into [into]. False when it did not come whole. */
internal suspend fun fetchDownload(calls: MachineCalls, threadId: String, tabId: String, o: Offered, into: File): Boolean = withContext(Dispatchers.IO) {
    var failed = false
    val status = FileOutputStream(into).use { out ->
        calls.stream("/api/preview-stream/download", mapOf("threadId" to threadId, "tabId" to tabId, "id" to o.id), 120_000) { bytes, n ->
            try {
                out.write(bytes, 0, n)
                true
            } catch (_: java.io.IOException) {
                failed = true
                false
            }
        }
    }
    val ok = status in 200..299 && !failed
    if (!ok) into.delete()
    ok
}

/** A PDF the machine serves itself, which a tab shows: its path (as written) and query (decoded). */
internal class PdfAsset(val path: String, val query: Map<String, String>) {
    val name: String get() = java.net.URLDecoder.decode(path.substringAfterLast('/'), "UTF-8").ifEmpty { "document.pdf" }
}

/**
 * T3 shared/preview.ts `previewPdfAssetUrl`: an `http(s)` tab at `/api/assets/….pdf` of the machine opens in the phone's own PDF
 * view, read through this connection. Only a loopback host counts here: any site can serve a page at that path.
 */
internal fun pdfAsset(url: String): PdfAsset? {
    val u = runCatching { java.net.URI(url) }.getOrNull() ?: return null
    if (u.scheme != "http" && u.scheme != "https") return null
    val path = u.rawPath ?: return null
    if (!path.startsWith("/api/assets/") || !path.endsWith(".pdf", ignoreCase = true)) return null
    if (u.host?.removeSurrounding("[", "]") !in LOOPBACK) return null
    val query = u.rawQuery.orEmpty().split('&').filter { it.isNotEmpty() }.associate { part ->
        java.net.URLDecoder.decode(part.substringBefore('='), "UTF-8") to java.net.URLDecoder.decode(part.substringAfter('=', ""), "UTF-8")
    }
    return PdfAsset(path, query)
}

private val LOOPBACK = setOf("localhost", "127.0.0.1", "0.0.0.0", "::1")

internal suspend fun fetchPdf(calls: MachineCalls, pdf: PdfAsset, into: File): Boolean = withContext(Dispatchers.IO) {
    var failed = false
    val status = FileOutputStream(into).use { out ->
        calls.stream(pdf.path, pdf.query, 120_000) { bytes, n ->
            try {
                out.write(bytes, 0, n)
                true
            } catch (_: java.io.IOException) {
                failed = true
                false
            }
        }
    }
    val ok = status in 200..299 && !failed
    if (!ok) into.delete()
    ok
}
