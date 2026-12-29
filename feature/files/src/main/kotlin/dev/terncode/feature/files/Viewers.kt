package dev.terncode.feature.files

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.text.Html
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.terncode.design.components.Button
import dev.terncode.design.components.Text
import dev.terncode.design.picture.ZoomedPicture
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.PageWords
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

@Composable
internal fun LocalFile(theme: Theme, kind: FileKind, file: File, host: FileHost, modifier: Modifier, overlays: Overlays? = null, onEntry: (File) -> Unit = {}) {
    when (kind) {
        FileKind.Picture -> PictureFile(theme, file, modifier)
        FileKind.Video, FileKind.Audio -> MediaFile(file, modifier)
        FileKind.Pdf -> PdfFile(theme, file, modifier)
        FileKind.Archive -> ArchiveFile(theme, file, modifier, overlays, onEntry)
        FileKind.Book -> BookFile(theme, file, modifier)
        else -> Column(modifier.padding(20.dp), Arrangement.spacedBy(12.dp)) {
            Text("${file.name}, ${sizeOf(file.length())}", Type.bodyM, theme.text.secondary)
            Button(theme, "Open in another app", Modifier.fillMaxWidth(), icon = Icons.Expand) { host.open(file) }
            Button(theme, "Share", Modifier.fillMaxWidth(), icon = Icons.Share) { host.share(file) }
        }
    }
}

internal fun sizeOf(n: Long): String = if (n < 1024) "$n B" else if (n < 1 shl 20) "${n / 1024} KB" else "%.1f MB".format(java.util.Locale.ENGLISH, n / 1048576.0)

@Composable
private fun PictureFile(theme: Theme, file: File, modifier: Modifier) {
    var failed by remember(file) { mutableStateOf(false) }
    val picture by produceState<ImageBitmap?>(null, file) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { d, info, _ ->
                    val scale = minOf(1f, 4096f / maxOf(info.size.width, info.size.height))
                    if (scale < 1) d.setTargetSize(maxOf(1, (info.size.width * scale).toInt()), maxOf(1, (info.size.height * scale).toInt()))
                }.asImageBitmap()
            }.getOrNull()
        }
        failed = value == null
    }
    val shown = picture
    when {
        failed -> PageWords(theme, "This picture cannot be shown.", modifier)
        shown != null -> ZoomedPicture(shown, null, modifier)
        else -> PageWords(theme, "Loading…", modifier)
    }
}

@Composable
private fun MediaFile(file: File, modifier: Modifier) = AndroidView(
    factory = { context ->
        VideoView(context).apply {
            val controls = MediaController(context)
            controls.setAnchorView(this)
            setMediaController(controls)
            setVideoPath(file.path)
            setOnPreparedListener {
                seekTo(1)
                controls.show(0)
            }
            setOnErrorListener { _, _, _ -> true }
        }
    },
    modifier, onRelease = { it.stopPlayback() },
)

/** One page of the document at a time is drawn: the renderer allows no more. */
private class Pdf(file: File) : AutoCloseable {
    private val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    private val renderer = PdfRenderer(descriptor)
    private val turn = Mutex()
    private var isOver = false
    val count: Int = renderer.pageCount

    suspend fun page(i: Int, width: Int): ImageBitmap? = turn.withLock {
        if (isOver) return null
        withContext(Dispatchers.IO) {
            runCatching {
                renderer.openPage(i).use { page ->
                    val bitmap = Bitmap.createBitmap(width, maxOf(1, width * page.height / page.width), Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(android.graphics.Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bitmap.asImageBitmap()
                }
            }.getOrNull()
        }
    }

    /** When the page that is being drawn is done. */
    override fun close() {
        isOver = true
        CoroutineScope(Dispatchers.IO).launch {
            turn.withLock {
                runCatching { renderer.close() }
                runCatching { descriptor.close() }
            }
        }
    }
}

@Composable
private fun PdfFile(theme: Theme, file: File, modifier: Modifier) {
    var isRead by remember(file) { mutableStateOf(false) }
    val known by produceState<Pdf?>(null, file) {
        value = withContext(Dispatchers.IO) { runCatching { Pdf(file) }.getOrNull() }
        isRead = true
    }
    val pdf = known ?: return PageWords(theme, if (isRead) "This document cannot be shown here." else "Loading…", modifier)
    DisposableEffect(pdf) { onDispose { pdf.close() } }
    LazyColumn(modifier, contentPadding = PaddingValues(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(pdf.count, { it }) { i ->
            val page by produceState<ImageBitmap?>(null, i) { value = pdf.page(i, 1080) }
            val shown = page
            if (shown == null) Box(Modifier.fillMaxWidth().aspectRatio(0.7f), Alignment.Center) { Text("${i + 1}", Type.bodyM, theme.text.tertiary) }
            else Image(shown, "Page ${i + 1}", Modifier.fillMaxWidth(), contentScale = ContentScale.FillWidth)
        }
    }
}

/** What parts the cells, and where the rows begin: `sep=;` as a spreadsheet writes it, else what the first line has more of. */
internal fun markOf(text: String): Pair<Char, Int> {
    val first = text.lineSequence().firstOrNull().orEmpty()
    if (first.length == 5 && first.startsWith("sep=", ignoreCase = true)) return first[4] to minOf(text.length, text.indexOf('\n').let { if (it < 0) text.length else it + 1 })
    var isQuoted = false
    val counts = IntArray(2)
    for (c in first) if (c == '"') isQuoted = !isQuoted else if (!isQuoted && c == ',') counts[0]++ else if (!isQuoted && c == ';') counts[1]++
    return (if (counts[1] > counts[0]) ';' else ',') to 0
}

/** Quoted as RFC 4180 says. Of many rows the first are shown. */
internal fun rowsOf(text: String, mark: Char, most: Int = 2_000): List<List<String>> {
    val rows = ArrayList<List<String>>()
    var row = ArrayList<String>()
    val cell = StringBuilder()
    var quoted = false
    var i = 0
    fun endCell() {
        row.add(cell.toString())
        cell.clear()
    }
    while (i < text.length && rows.size < most) {
        val c = text[i]
        when {
            quoted && c == '"' && text.getOrNull(i + 1) == '"' -> {
                cell.append('"')
                i++
            }
            c == '"' && (quoted || cell.isEmpty()) -> quoted = !quoted
            quoted -> cell.append(c)
            c == mark -> endCell()
            c == '\n' -> {
                endCell()
                rows.add(row)
                row = ArrayList()
            }
            c != '\r' -> cell.append(c)
        }
        i++
    }
    if (rows.size < most && (cell.isNotEmpty() || row.isNotEmpty())) {
        endCell()
        rows.add(row)
    }
    return rows
}

@Composable
internal fun TableView(theme: Theme, text: String, isTabs: Boolean, modifier: Modifier) {
    val rows = remember(text) { if (isTabs) rowsOf(text, '\t') else markOf(text).let { (mark, from) -> rowsOf(text.substring(from), mark) } }
    val columns = rows.maxOfOrNull { it.size } ?: 0
    SelectionContainer(modifier) {
        Box(Modifier.horizontalScroll(rememberScrollState())) {
            LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                items(rows.size, { it }) { r ->
                    Row(Modifier.drawBehind { drawRect(theme.stroke.subtle, Offset(0f, size.height - 1), Size(size.width, 1f)) }) {
                        for (c in 0 until columns) Text(rows[r].getOrElse(c) { "" }, if (r == 0) Type.labelL else Type.labelM, if (r == 0) theme.text.primary else theme.text.secondary, Modifier.width(140.dp).padding(horizontal = 12.dp, vertical = 9.dp), maxLines = 3)
                    }
                }
            }
        }
    }
}

/** The words of a book, part by part, without its looks. */
@Composable
private fun BookFile(theme: Theme, file: File, modifier: Modifier) {
    val parts by produceState<List<String>?>(null, file) { value = withContext(Dispatchers.IO) { runCatching { bookOf(file) }.getOrDefault(emptyList()) } }
    val all = parts ?: return PageWords(theme, "Loading…", modifier)
    SelectionContainer(modifier) {
        LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
            if (all.isEmpty()) item { PageWords(theme, "This book cannot be shown.") }
            items(all) { Text(it, Type.bodyL, theme.text.primary, Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) }
        }
    }
}

private fun bookOf(file: File): List<String> = ZipFile(file).use { z ->
    fun text(name: String) = z.getEntry(name)?.let { e -> z.getInputStream(e).use { it.atMost(4 shl 20).toString(Charsets.UTF_8) } }
    val pack = Regex("full-path=\"([^\"]+)\"").find(text("META-INF/container.xml").orEmpty())?.groupValues?.get(1) ?: return emptyList()
    val opf = text(pack).orEmpty()
    val base = pack.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
    val items = Regex("<item\\b[^>]*>").findAll(opf).associate { m -> attribute(m.value, "id") to attribute(m.value, "href") }
    Regex("<itemref\\b[^>]*>").findAll(opf).mapNotNull { m -> items[attribute(m.value, "idref")] }.toList().flatMap { href ->
        val html = text(base + java.net.URLDecoder.decode(href.substringBefore('#'), "UTF-8")).orEmpty()
        Html.fromHtml(html.substringAfter("<body").substringAfter('>', html), Html.FROM_HTML_MODE_COMPACT).toString().split("\n\n").map { it.trim() }.filter { it.isNotEmpty() }
    }
}

private fun attribute(tag: String, name: String): String = Regex("\\b$name=\"([^\"]*)\"").find(tag)?.groupValues?.get(1).orEmpty()

/**
 * A page without scripts and without a network. With [page] (its path in the workspace) it loads its styles, pictures and
 * fonts beside it through the machine ([load]), as T3's preview does ([HtmlPreview]); nothing else is fetched. A tapped link
 * goes to [onLink]; no other navigation happens.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun WebPreview(theme: Theme, html: String, modifier: Modifier, page: String? = null, load: suspend (String) -> File? = { null }, onLink: (HtmlPreview.Link) -> Unit = {}) = AndroidView(
    factory = { context ->
        WebView(context).apply {
            settings.javaScriptEnabled = false
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.blockNetworkLoads = true
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            setBackgroundColor(theme.bg.base.toArgb())
            webViewClient = object : WebViewClient() {
                // Only a tap leads anywhere (not a page's own refresh), and out of the preview.
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (request.isForMainFrame && request.hasGesture()) HtmlPreview.linkOf(request.url.toString())?.let { link -> view.post { onLink(link) } }
                    return true
                }

                override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                    (view.parent as? android.view.ViewGroup)?.removeView(view)
                    return true
                }

                // Not on the main thread: a workspace file may wait for the machine here.
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    if (request.url.scheme == "data" || request.url.scheme == "about") return null
                    val path = page?.let { HtmlPreview.served(it, request.url.toString()) } ?: return nothing()
                    val file = runBlocking { withTimeoutOrNull(30_000) { load(path) } } ?: return nothing()
                    return try {
                        WebResourceResponse(HtmlPreview.typeOf(path), if (HtmlPreview.isText(path)) "utf-8" else null, file.inputStream())
                    } catch (_: java.io.IOException) {
                        nothing()
                    }
                }
            }
        }
    },
    modifier, onRelease = { it.destroy() },
) { it.loadDataWithBaseURL(page?.let(HtmlPreview::baseOf), html, "text/html", "utf-8", null) }

private fun nothing() = WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
