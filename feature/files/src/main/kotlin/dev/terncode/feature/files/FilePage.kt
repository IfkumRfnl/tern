package dev.terncode.feature.files

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import dev.terncode.calls.Answer
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.flag
import dev.terncode.calls.list
import dev.terncode.calls.long
import dev.terncode.calls.text
import dev.terncode.calls.trouble
import dev.terncode.calls.words
import dev.terncode.design.components.Chip
import dev.terncode.design.components.ChipTone
import dev.terncode.design.components.HairlineProgress
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.TopBar
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.Choice
import dev.terncode.design.page.PageFailed
import dev.terncode.design.page.PageWords
import dev.terncode.design.page.choose
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.prose.Prose
import dev.terncode.feature.prose.ProseText
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** How a file is shown, by its name. */
internal enum class FileKind { Code, Markdown, Picture, Video, Audio, Pdf, Table, Archive, Book, Web, Other }

internal fun kindOf(name: String): FileKind = when (name.substringAfterLast('.', "").lowercase()) {
    "md", "markdown", "mdx" -> FileKind.Markdown
    "png", "jpg", "jpeg", "gif", "webp", "bmp", "avif", "heic", "ico" -> FileKind.Picture
    "mp4", "webm", "mkv", "mov", "m4v", "3gp" -> FileKind.Video
    "mp3", "wav", "wave", "ogg", "oga", "m4a", "m4b", "m4r", "flac", "aac", "opus", "aiff", "weba" -> FileKind.Audio
    "pdf" -> FileKind.Pdf
    "csv", "tsv" -> FileKind.Table
    "zip", "jar", "apk", "aar" -> FileKind.Archive
    "epub" -> FileKind.Book
    "html", "htm", "svg" -> FileKind.Web
    "exe", "dll", "so", "bin", "class", "o", "a", "db", "sqlite", "ttf", "otf", "woff", "woff2", "gz", "7z", "tar", "rar" -> FileKind.Other
    else -> FileKind.Code
}

/** What the page needs of the app. */
interface FileHost {
    /**
     * A copy on this phone, anew each time. [most]: its bytes, null for as many as there is room for. [aside]: nothing on the page
     * shows that it is on its way. Null: it did not come, and [failed] says why.
     */
    suspend fun fetch(path: String, name: String, most: Long? = null, aside: Boolean = false, failed: (String) -> Unit = {}): File?

    /** Plays a video or a sound ([isSound]) as it comes from the machine, however large it is; or its [file], when that is on this phone. */
    val player: (@Composable (theme: Theme, path: String, file: File?, isSound: Boolean, modifier: Modifier) -> Unit)? get() = null

    fun open(file: File)
    fun share(file: File)
    fun copy(text: String)
    fun link(address: String)

    /** The whole path, as the machine writes it; null where there is none. */
    fun fullPath(path: String): String? = null

    /** A folder that was opened as a file shows in the tree instead (T3 `filesystem.getMetadata`). */
    fun openFolder(path: String) {}

    /** A message's attachment: its size shows under the name (T3 AttachmentFileScreen). */
    val attachment: Boolean get() = false

    /** Puts the file into the message being written, as T3's "Add to chat"; null where there is none. */
    val attach: ((File) -> Unit)? get() = null

    /** How large a file a message takes. */
    val mostAttached: Long? get() = null

    /** The pictures and videos a markdown file shows, beside it in the workspace (T3 `FileMarkdownPreview`); null where none load. */
    val pictures: dev.terncode.feature.prose.ProsePictures? get() = null

    /** Word wrap of code, kept: T3's `appearance.codeWordBreak`, one choice with the diffs. */
    var wrap: Boolean
        get() = false
        set(@Suppress("UNUSED_PARAMETER") on) {}

    /** Puts lines of the file into the message, with a comment or without one (T3 ThreadFilesRouteScreen "Quote"); null where there is no thread. */
    val quote: ((path: String, first: Int, lines: List<String>, comment: String) -> Unit)? get() = null

    /** Into the phone's pictures or videos (T3 "Save image", "Save video"); null where it cannot. */
    val save: ((File) -> Unit)? get() = null

    /** A video of the machine's into the phone's videos, as it comes. */
    fun saveVideo(path: String, name: String) = Unit
}

internal sealed interface Read {
    data object Waiting : Read
    /** [size]: of the whole file, when the machine said it; [cut]: only its first part is here. */
    class Text(val text: String, val cut: Boolean, val size: Long = 0) : Read
    class Local(val file: File) : Read

    /** A video or a sound of the machine's: its player reads it. */
    data object Played : Read
    class Failed(val words: String) : Read
    data object Folder : Read
}

/** One file of a machine, or one that is on this phone already ([local]). */
@Composable
fun FilePage(theme: Theme, calls: MachineCalls?, place: Place?, path: String, line: Int, local: File?, host: FileHost, onBack: () -> Unit, overlays: Overlays? = null) {
    val name = path.replace('\\', '/').substringAfterLast('/')
    val kind = remember(name) { kindOf(name) }
    var round by remember { mutableIntStateOf(0) }
    var read by remember(path) { mutableStateOf<Read>(Read.Waiting) }
    var reading by remember(path) { mutableStateOf(true) }
    val picks = remember(path) { LinePicks() }
    var raw by remember(path) { mutableStateOf(line > 0) }
    var wrap by remember { mutableStateOf(host.wrap) }
    // An archive's entry, opened here in the same viewers (T3 ZipArchiveView).
    var entry by remember(path) { mutableStateOf<File?>(null) }
    val asText = kind == FileKind.Code || kind == FileKind.Markdown || kind == FileKind.Table || kind == FileKind.Web
    LaunchedEffect(path, round) {
        reading = true
        var next: Read = when {
            local != null -> if (asText) readLocal(local) else Read.Local(local)
            calls == null || place == null -> Read.Failed("The machine is not there")
            asText -> readText(calls, place, path, name, host)
            (kind == FileKind.Video || kind == FileKind.Audio) && host.player != null -> Read.Played
            else -> fetched(host, path, name)
        }
        // T3 ThreadFilesRouteScreen: a folder's path shows its entries, not a read error.
        if (next is Read.Failed && read !is Read.Text && read !is Read.Local && local == null && calls != null && isFolder(calls, host.fullPath(path))) next = Read.Folder
        reading = false
        // T3 c7f67ecb0: what is open stays open when it cannot be read again.
        if (next is Read.Failed && (read is Read.Text || read is Read.Local)) overlays?.toast(next.words) else read = next
        // As T3: past the 1 MB preview the whole text comes as a file, up to 8 MB; the preview shows until it is here.
        val first = read as? Read.Text ?: return@LaunchedEffect
        if (first.cut && local == null && first.size in 1..FULL) host.fetch(path, name)?.let { whole(it) }?.let { read = it }
    }
    // The machine came back: what could not be read is read now.
    LaunchedEffect(calls, path) { calls?.online?.drop(1)?.collect { if (it && read is Read.Failed) round++ } }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    // An entry stands over its archive, which keeps its place, its search and its folders.
    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().then(if (entry != null) Modifier.clearAndSetSemantics {} else Modifier).surface(theme.bg.base).windowInsetsPadding(WindowInsets.statusBars)) {
        TopBar(theme, name, line = { list.canScrollBackward }, onBack = onBack, end = {
            IconButton(theme, Icons.Share, "Share") { scope.launch { shareIt(read, local, path, name, host, overlays) } }
            if (overlays != null) IconButton(theme, Icons.More, "More") { fileMenu(overlays, kind, read, local, path, name, host, scope) { round++ } }
        })
        if (host.attachment && local != null && local.path == path) {
            dev.terncode.design.components.Text("Attachment · ${sizeOf(local.length())}", dev.terncode.design.tokens.Type.labelM, theme.text.secondary, Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        }
        HairlineProgress(theme, reading)
        val body = Modifier.weight(1f).fillMaxWidth()
        when (val r = read) {
            Read.Waiting -> PageWords(theme, "Loading…", body)
            is Read.Failed -> Column(body) { PageFailed(theme, r.words) { round++ } }
            Read.Folder -> Column(body.padding(16.dp), Arrangement.spacedBy(12.dp)) {
                PageWords(theme, "This is a folder.")
                dev.terncode.design.components.Button(theme, "Open folder", Modifier.fillMaxWidth()) { host.openFolder(path) }
            }
            Read.Played -> key(round) { host.player?.invoke(theme, path, null, kind == FileKind.Audio, body) }
            is Read.Local -> key(r) { LocalFile(theme, kind, r.file, host, body, overlays) { entry = it } }
            is Read.Text -> {
                if (r.cut) PageWords(theme, if (r.size in 1..FULL) "Preview limited to the first 1 MB. The whole file is on its way." else "Preview limited to the first 1 MB of a truncated file.")
                when {
                    kind == FileKind.Markdown && !raw -> {
                        val prose = remember(r) { ProseText.of(r.text.removeSuffix("\n")) }
                        Prose(theme, prose, body.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp), pictures = host.pictures, onLink = host::link)
                    }
                    kind == FileKind.Table && !raw -> TableView(theme, r.text, name.endsWith(".tsv", true), body)
                    kind == FileKind.Web && !raw && name.endsWith(".svg", ignoreCase = true) -> SvgFile(theme, r.text, body)
                    kind == FileKind.Web && !raw -> WebPreview(theme, r.text, body, place?.takeIf { local == null && calls != null }?.inside(path)?.ifEmpty { null }, { p -> host.fetch(p, p.substringAfterLast('/')) }) { link -> openLink(host, link) }
                    else -> CodeView(theme, r.text, name, wrap, line, body, list, picks.takeIf { it.on })
                }
            }
        }
        val text = read as? Read.Text
        if (text != null && picks.on) PickBar(theme, picks, text.text, path, host, overlays)
        else if (text != null) Row(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars).padding(horizontal = 16.dp, vertical = 9.dp), Arrangement.spacedBy(8.dp, androidx.compose.ui.Alignment.End)) {
            val shows = kind != FileKind.Code
            if (shows) Chip(theme, if (raw) "Preview" else "Source", icon = if (raw) Icons.Eye else Icons.File) { raw = !raw }
            if (!shows || raw) Chip(theme, "Wrap", tone = if (wrap) ChipTone.Accent else ChipTone.Plain, icon = Icons.Wrap) {
                wrap = !wrap
                host.wrap = wrap
            }
            if ((!shows || raw) && host.quote != null) Chip(theme, "Quote", icon = Icons.Select) { picks.on = true }
            Chip(theme, if (text.cut) "Copy preview" else "Copy", icon = Icons.Copy) { host.copy(text.text) }
        }
    }
    entry?.let { e ->
        BackHandler { entry = null }
        // Nothing falls through to the archive under it.
        Box(Modifier.fillMaxSize().pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }) { FilePage(theme, null, null, e.name, 0, e, host, { entry = null }, overlays) }
    }
    }
}

private suspend fun shareIt(read: Read, local: File?, path: String, name: String, host: FileHost, overlays: Overlays?) {
    val file = local ?: (read as? Read.Local)?.file ?: brought(host, path, name, overlays)
    if (file != null) host.share(file) else if (read is Read.Text) host.copy(read.text)
}

/** For what was asked of it, and is not on this phone yet: that takes a while, or fails, and both are said. */
private suspend fun brought(host: FileHost, path: String, name: String, overlays: Overlays?, most: Long? = null): File? {
    overlays?.toast("Fetching the file…")
    return host.fetch(path, name, most, aside = true) { overlays?.toast(it) }
}

private suspend fun fetched(host: FileHost, path: String, name: String): Read {
    var why = "The file did not come"
    return host.fetch(path, name) { why = it }?.let { Read.Local(it) } ?: Read.Failed(why)
}

private suspend fun readLocal(file: File): Read = withContext(Dispatchers.IO) {
    try {
        val bytes = file.inputStream().use { it.atMost(MOST) }
        val cut = file.length() > MOST
        decodePreview(bytes, cut)?.let { Read.Text(it.removePrefix(Char(0xFEFF).toString()), cut) } ?: Read.Local(file)
    } catch (_: java.io.IOException) {
        Read.Failed("The file cannot be read")
    }
}

private suspend fun isFolder(calls: MachineCalls, at: String?): Boolean {
    if (at == null) return false
    val answer = calls.ask("filesystem.getMetadata", buildJsonObject { put("paths", kotlinx.serialization.json.buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive(at)) }) })
    return (answer as? Answer.Given)?.value.list("entries").firstOrNull()?.let { it as? kotlinx.serialization.json.JsonObject }.words("kind") == "directory"
}

private suspend fun readText(calls: MachineCalls, place: Place, path: String, name: String, host: FileHost): Read {
    val answer = calls.ask("projects.readFile", buildJsonObject {
        put("cwd", place.folder)
        put("relativePath", path)
    })
    if (answer is Answer.Given) return Read.Text(answer.value.words("contents"), answer.value.flag("truncated"), answer.value.long("byteLength") ?: 0)
    // Not UTF-8, or not text after all: T3 decodes the bytes (GB18030 too) before it gives up.
    if (answer is Answer.Refused && answer.error.text("failure") == "binary_file") host.fetch(path, name)?.let { return readLocal(it) }
    return Read.Failed(answer.trouble(calls.name).orEmpty())
}

/** The whole of a file that was cut, as text; null for one larger than T3 reads on a phone. */
private suspend fun whole(file: File): Read? = withContext(Dispatchers.IO) {
    try {
        if (file.length() > FULL) null else Read.Text(file.readText(Charsets.UTF_8), false, file.length())
    } catch (_: java.io.IOException) {
        null
    }
}

/** What else can be done with it, as T3's file menu offers: its path, the message, saving a picture or video, a fresh read. */
private fun fileMenu(overlays: Overlays, kind: FileKind, read: Read, local: File?, path: String, name: String, host: FileHost, scope: CoroutineScope, again: () -> Unit) {
    val all = ArrayList<Choice<Int>>()
    val media = kind == FileKind.Picture || kind == FileKind.Video
    host.fullPath(path)?.let { all += Choice(0, if (media) "Copy full path" else "Copy path", it, Icons.Copy) }
    val relative = path.takeIf { media && local == null && !Place.isAbsolute(it) }?.let { p -> if (host.fullPath(p)?.contains('\\') == true) p.replace('/', '\\') else p }
    relative?.let { all += Choice(3, "Copy relative path", it, Icons.Copy) }
    if (media && host.save != null) all += Choice(4, if (kind == FileKind.Video) "Save video" else "Save image", icon = Icons.Image)
    if (host.attach != null) all += Choice(1, "Add to chat", "It goes with the next message", Icons.Plus)
    // T3 ThreadFilesRouteScreen "Open in browser": the page, handed to a browser on this phone.
    if (kind == FileKind.Web && !name.endsWith(".svg", ignoreCase = true)) all += Choice(5, "Open in browser", icon = Icons.Globe)
    if (local == null) all += Choice(2, "Refresh", icon = Icons.Refresh)
    val here = local ?: (read as? Read.Local)?.file
    fun file(most: Long? = null, then: (File) -> Unit) = scope.launch { (here ?: brought(host, path, name, overlays, most))?.let(then) }
    overlays.choose(name, all, find = false) { what ->
        when (what) {
            0 -> host.fullPath(path)?.let(host::copy)
            1 -> file(host.mostAttached) { f -> host.attach?.invoke(f) }
            3 -> relative?.let(host::copy)
            4 -> if (kind == FileKind.Video && here == null) host.saveVideo(path, name) else file { f -> host.save?.invoke(f) }
            5 -> file { f -> host.open(f) }
            else -> again()
        }
    }
}

/** A link of an HTML preview: a workspace file opens here by its whole path, an address on the web as any other. */
private fun openLink(host: FileHost, link: HtmlPreview.Link) = when (link) {
    is HtmlPreview.Link.File -> host.link((host.fullPath(link.path) ?: link.path) + if (link.fragment.isEmpty()) "" else "#${link.fragment}")
    is HtmlPreview.Link.Web -> host.link(link.address)
}

private const val MOST = 2 shl 20

/** T3's `MOBILE_FULL_FILE_MAX_BYTES`: a phone lays out every row of what it shows. */
private const val FULL = 8L shl 20
