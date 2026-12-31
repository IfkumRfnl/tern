package dev.terncode.shell

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import dev.terncode.design.tokens.Theme
import dev.terncode.diff.ReviewComment
import dev.terncode.feature.files.FileHost
import dev.terncode.feature.files.FilePage
import dev.terncode.feature.files.FilesModel
import dev.terncode.feature.files.FilesPage
import dev.terncode.feature.files.Place
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.thread.ui.MediaPlace
import dev.terncode.feature.thread.view.VideoStream
import dev.terncode.live.AttachDesk
import dev.terncode.live.CopyNote
import dev.terncode.live.Drafts
import dev.terncode.live.LinkPaths
import dev.terncode.live.Picked
import dev.terncode.live.SharedFiles
import dev.terncode.live.ThreadLinks
import dev.terncode.live.WebLinks
import dev.terncode.live.WebStream
import dev.terncode.nav.Destination
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Files: the tree as `Files/<place>/tree/<open folder>`, one as `Files/<place>/file/<path>/<line>`, one that is on this phone as `Files///<threadless>/local/<path>`. */
internal class FilesFeature(private val app: AppModel) : Feature {
    private val trees = Opened<FilesModel>(app)

    @Composable
    override fun Screen(theme: Theme, at: Destination, onBack: () -> Unit) {
        val to = at as? Destination.At ?: return
        val backend = app.phone?.backend ?: return
        val context = LocalContext.current
        val place = Place(to[0], to[1], to[2])
        if (to[3] == "tree") {
            val model = trees.of(to) { FilesModel(backend.calls(place.environmentId), place).also { if (to[4].isNotEmpty()) it.reveal(to[4]) } }
            val project = backend.inbox.row(ThreadKey(place.environmentId, place.threadId))?.project?.name
            return FilesPage(theme, model, project ?: place.folder.replace('\\', '/').trimEnd('/').substringAfterLast('/').ifEmpty { "Files" }, { path, line -> app.stack.push(file(place, path, line)) }, onBack)
        }
        val host = remember(to, context) { Host(app, place, to[4], context) }
        val local = if (to[3] == "local") File(to[4]) else null
        FilePage(theme, if (local == null) backend.calls(place.environmentId) else null, place, to[4], to[5].toIntOrNull() ?: 0, local, host, onBack, app.overlays)
    }

    @Composable
    override fun ScopeList(theme: Theme) = Unit

    private class Host(private val app: AppModel, private val place: Place, private val path: String, private val context: Context) : FileHost {
        override suspend fun fetch(path: String, name: String, most: Long?, aside: Boolean, failed: (String) -> Unit): File? {
            val files = app.phone?.backend?.files ?: return null
            if (!aside) return files.fetch(place.environmentId, place.resource(path), name, again = true, most, failed = failed)
            return CopyNote.during(context, name, null) { seen -> files.fetch(place.environmentId, place.resource(path), name, again = true, most, seen, failed) }
        }

        /** As T3's WorkspaceFileVideoPreview: the player reads it from the machine, which nothing of it needs to leave before. */
        override val player: (@Composable (Theme, String, File?, Boolean, Modifier) -> Unit) = { theme, path, file, isSound, modifier ->
            val stream = remember(path, file) {
                val backend = app.phone?.backend
                if (file != null || backend == null) null
                else VideoStream { WebStream.ofMachine(backend.calls(place.environmentId).file(place.resource(path)), { backend.calls(place.environmentId).name }) }
            }
            MediaPlace(theme, file, stream, isSound, modifier)
        }

        override fun open(file: File) = start(Intent(Intent.ACTION_VIEW).setDataAndType(SharedFiles.uri(context, file), SharedFiles.typeOf(file.name)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))

        override fun share(file: File) = start(
            Intent.createChooser(Intent(Intent.ACTION_SEND).setType(SharedFiles.typeOf(file.name)).putExtra(Intent.EXTRA_STREAM, SharedFiles.uri(context, file)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null),
        )

        override fun copy(text: String) {
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Text", text))
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) app.overlays?.toast("Copied")
        }

        /** As T3's "Copy path": with the folder's own separators. */
        override fun fullPath(path: String): String? {
            if (Place.isAbsolute(path)) return path
            if (place.folder.isEmpty()) return null
            val windows = '\\' in place.folder
            val joined = place.folder.trimEnd('/', '\\') + "/" + path.trimStart('/', '\\')
            return if (windows) joined.replace('/', '\\') else joined
        }

        /** In place of this page: the tree with that folder open. */
        override fun openFolder(path: String) {
            app.stack.pop()
            app.stack.push(place.inside(path)?.let { tree(place, it) } ?: tree(Place(place.environmentId, path, place.threadId)))
        }

        override val attachment get() = place.folder.isEmpty() && File(path).isAbsolute

        override var wrap: Boolean
            get() = ReviewPrefs.wrap(context)
            set(on) = ReviewPrefs.keepWrap(context, on)

        /** Into the message of the thread it is of, as T3's `review-comment` record of a file. */
        override val quote: ((String, Int, List<String>, String) -> Unit)? = if (place.threadId.isEmpty()) null else { path, first, lines, comment ->
            app.phone?.backend?.let { backend ->
                backend.contexts.add(ThreadKey(place.environmentId, place.threadId), LineNote(ReviewComment.ofFile(path, first, lines, comment), first + lines.size - 2).piece())
                app.overlays?.toast("Quoted in the message")
            }
        }

        /** T3 "Save image" / "Save video": into the phone's gallery. */
        override val save: ((File) -> Unit) = { file ->
            app.scope.launch {
                if (SharedFiles.typeOf(file.name).startsWith("video/")) saveVideo(app, context, file)
                else app.overlays?.toast(if (withContext(Dispatchers.IO) { savePicture(context, file) }) "Saved" else "Could not save image")
            }
        }

        override fun saveVideo(path: String, name: String) {
            app.scope.launch { saveVideo(app, context, place.environmentId, place.resource(path), name) }
        }

        override val mostAttached get() = AttachDesk.MOST_FILE

        override val pictures by lazy { FilePictures.of(app, place, path, fullPath(path), PictureSheet(app, context, place.environmentId)) }

        /** Into the draft of the thread it is of, or of the new thread. */
        override val attach: ((File) -> Unit) = { file ->
            app.phone?.backend?.let { backend ->
                val draft = if (place.threadId.isEmpty()) Drafts.NEW else Drafts.key(place.environmentId, place.threadId)
                backend.attachments.add(draft, listOf { Picked(file.name, SharedFiles.typeOf(file.name)) { file.inputStream() } })
                app.overlays?.toast("Added to the message")
            }
        }

        /** A file beside this one opens here; `#L12` at that line. */
        override fun link(address: String) {
            val thread = ThreadLinks.parse(address, place.environmentId)
            // A pull request or an issue of a project opens here.
            val here = app.phone?.backend?.let { WebLinks.destination(it, place.environmentId, "", address) }
            when {
                thread != null -> app.stack.push(Destination.Thread(thread.environmentId, thread.threadId))
                here != null -> app.stack.push(here)
                address.startsWith("https://") || address.startsWith("http://") || address.startsWith("mailto:") -> openWebLink(app, address) { start(Intent(Intent.ACTION_VIEW, Uri.parse(address)).addCategory(Intent.CATEGORY_BROWSABLE)) }
                place.folder.isNotEmpty() -> {
                    val target = address.substringBefore('#')
                    val line = Regex("^L(\\d+)").find(address.substringAfter('#', ""))?.groupValues?.get(1)?.toIntOrNull() ?: 0
                    // A line of this same file.
                    if (target.isEmpty()) return app.stack.push(file(place, path, line)).let { }
                    val beside = if (Place.isAbsolute(target)) target else path.replace('\\', '/').substringBeforeLast('/', "").let { if (it.isEmpty()) target else "$it/$target" }
                    app.stack.push(file(place, place.inside(beside)?.ifEmpty { null } ?: LinkPaths.resolve(beside, place.folder, null) ?: beside, line))
                }
            }
        }

        private fun start(intent: Intent) {
            try {
                context.startActivity(intent)
            } catch (_: ActivityNotFoundException) {
                app.overlays?.toast("Nothing on this phone opens that")
            }
        }
    }

    companion object {
        fun tree(place: Place, open: String = "") = Destination.At(FeatureKey.Files, place.environmentId, place.folder, place.threadId, "tree", open)

        fun file(place: Place, path: String, line: Int) = Destination.At(FeatureKey.Files, place.environmentId, place.folder, place.threadId, "file", path, line.toString())

        fun local(file: File) = Destination.At(FeatureKey.Files, "", "", "", "local", file.path)
    }
}
