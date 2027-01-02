// The menu of a link chip in a reply is ported from T3 Code apps/mobile/src/features/threads/fileChipMenu.ts and
// ThreadFeed.tsx (fileContextMenu, onFileContextMenuAction) at bd8b92385 (MIT, see NOTICE).
package dev.terncode.shell

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.MenuItem
import dev.terncode.feature.browser.Tunnel
import dev.terncode.feature.files.Place
import dev.terncode.calls.text
import dev.terncode.live.CopyNote
import dev.terncode.live.FileLinks
import dev.terncode.live.LinkPaths
import dev.terncode.live.LinkPlaces
import dev.terncode.live.SharedFiles
import dev.terncode.live.ThreadLinks
import dev.terncode.markdown.Target
import dev.terncode.nav.Destination
import java.io.File
import java.net.URLDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A file link as T3's resolveFileChipTarget sees it: its whole path, and its path inside the workspace. */
internal class FileChip(val fullPath: String?, val relativePath: String?, /** As the reply has it. */ val written: String = relativePath.orEmpty()) {
    val name: String get() = (fullPath ?: relativePath).orEmpty().replace('\\', '/').substringAfterLast('/')

    companion object {
        /** `src/x.kt`, `./x.kt:12`, `file:///c:/x.kt#L12`; null for an address of the web, or nothing to name. */
        fun of(href: String, place: Place?, home: String? = null): FileChip? {
            if (WEB.containsMatchIn(href) && !href.startsWith("file:", ignoreCase = true)) return null
            val written = pathOf(href).ifEmpty { return null }
            val path = if (place == null) written else LinkPaths.resolve(written, place.folder, home) ?: return null
            val inside = place?.inside(path)?.ifEmpty { null }
            val full = when {
                isAbsolute(path) -> path
                place != null && inside != null -> place.folder.replace('\\', '/').trimEnd('/') + "/" + inside
                else -> null
            }
            if (full == null && inside == null) return null
            return FileChip(full, inside, written)
        }

        /** As T3's formatFilePathForClipboard: a Windows machine's path with its own slashes. */
        fun clipboard(path: String, host: String?): String = if (WINDOWS.containsMatchIn(host ?: path)) path.replace('/', '\\') else path

        fun pathOf(href: String): String = split(href).first

        /** The path and the line, 0 for none. The address ends at its own `#`: one written `%23` is of the file's name (T3 7fc930316). */
        fun split(href: String): Pair<String, Int> {
            val plain = href.removePrefix("file://").substringBefore('#').let { h -> runCatching { URLDecoder.decode(h.replace("+", "%2B"), "UTF-8") }.getOrDefault(h) }
                .let { if (Regex("^/[A-Za-z]:/.*").matches(it)) it.drop(1) else it }
            HASH.find(href.substringAfter('#', ""))?.let { return plain to (it.groupValues[1].toIntOrNull() ?: 0) }
            val line = LINE.find(plain) ?: return plain to 0
            return plain.substring(0, line.range.first) to (line.groupValues[1].toIntOrNull() ?: 0)
        }

        private fun isAbsolute(path: String) = path.startsWith('/') || path.startsWith('\\') || WINDOWS.containsMatchIn(path)

        private val WEB = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://")
        private val WINDOWS = Regex("^[A-Za-z]:[\\\\/]")
        private val HASH = Regex("^[Ll](\\d+)")
        private val LINE = Regex(":(\\d+)(?:[-:].*)?$")
    }
}

/** A file a reply names opens where the workspace has it: `Foo.kt` is looked for, as T3 does (FileLinks). */
internal fun openFound(app: AppModel, place: Place, path: String, line: Int, written: String = path, places: () -> LinkPlaces = { LinkPlaces.NONE }) {
    val backend = app.phone?.backend
    if (backend == null || !FileLinks.isLookedFor(written)) {
        app.stack.push(FilesFeature.file(place, path, line))
        return
    }
    val from = app.stack.top
    app.scope.launch {
        val slow = launch {
            delay(SLOW_MILLIS)
            app.overlays?.toast("Looking for ${path.substringAfterLast('/')}…")
        }
        val found = FileLinks.find(backend.calls(place.environmentId), place.folder, path, written, places())
        slow.cancel()
        // Who has gone on meanwhile is not taken away from there.
        if (app.stack.top === from) app.stack.push(FilesFeature.file(place, found, line))
    }
}

private const val SLOW_MILLIS = 800L

/** `/workflows?env=…&run=…`, as T3's web app names one run (T3 packages/shared/src/workflowRunLinks.ts `parseWorkflowRunHref`). */
internal fun workflowRun(href: String): Destination.At? {
    if (!href.startsWith("/workflows?")) return null
    val query = Uri.parse(href)
    val environmentId = query.getQueryParameter("env")?.takeIf { it.isNotBlank() } ?: return null
    val run = query.getQueryParameter("run")?.takeIf { it.isNotBlank() } ?: return null
    return Destination.At(FeatureKey.Workflows, environmentId, run)
}

/** What a long press on a link of a reply offers. [open] does what a tap does. */
internal class LinkMenus(
    private val app: AppModel,
    private val context: Context,
    private val environmentId: String,
    private val place: () -> Place?,
    private val open: (Target) -> Unit,
    private val copy: (String) -> Unit,
    private val places: () -> LinkPlaces = { LinkPlaces.NONE },
    /** Opens the diff of the latest turn that changed a file of the workspace; null when none did. */
    private val diff: (String) -> (() -> Unit)? = { null },
) {
    fun of(target: Target): List<MenuItem>? {
        val href = target.href
        ThreadLinks.parse(href, environmentId)?.let { key ->
            return listOf(
                MenuItem.Action("Open thread", Icons.Thought) { open(target) },
                MenuItem.Action("Copy link", Icons.Link) { copied(ThreadLinks.hosted(key)) },
            )
        }
        if (Tunnel.localOf(href) != null) return listOf(
            MenuItem.Action("Open on this device", Icons.Laptop) { open(target) },
            MenuItem.Action("Copy link", Icons.Link) { copied(href) },
        )
        val here = place()
        // T3 EnrichedMarkdownText on Android: any other link opens or copies.
        val chip = FileChip.of(href, here, app.phone?.backend?.calls(environmentId)?.config?.value.text("homeDirectory")) ?: return listOf(
            MenuItem.Action("Open link", Icons.Globe) { open(target) },
            MenuItem.Action("Copy link", Icons.Link) { copied(href) },
        )
        val type = SharedFiles.typeOf(chip.name).takeIf { it != "application/octet-stream" }
        val library = type?.let { if (it.startsWith("image/")) "Save image" else if (it.startsWith("video/")) "Save video" else null }
        return buildList {
            chip.relativePath?.let(diff)?.let { open -> add(MenuItem.Action("Open diff", Icons.Stack) { open() }) }
            if (chip.fullPath != null) add(MenuItem.Action("Copy full path", Icons.Copy) { resolved(here, chip) { c -> c.fullPath?.let { copied(FileChip.clipboard(it, it)) } } })
            if (chip.relativePath != null) add(MenuItem.Action("Copy relative path", Icons.Copy) { resolved(here, chip) { c -> c.relativePath?.let { copied(FileChip.clipboard(it, c.fullPath)) } } })
            add(MenuItem.Action("Open in file viewer", Icons.File) { open(target) })
            if (here != null && library != null) add(MenuItem.Action(library, Icons.Image) {
                if (type.startsWith("video/")) saved(here, chip) else fetched(here, chip) { save(it) }
            })
            if (here != null && type != null) add(MenuItem.Action(if (library != null) "Share" else "Save or share", Icons.Share) { fetched(here, chip) { share(it, type) } })
        }
    }

    private fun copied(text: String) = copy(text)

    /** T3 copies the path of the file the workspace has, as a tap would open it. */
    private fun resolved(place: Place?, chip: FileChip, then: (FileChip) -> Unit) {
        val relative = chip.relativePath
        val backend = app.phone?.backend
        if (place == null || relative == null || backend == null || !FileLinks.isLookedFor(chip.written)) return then(chip)
        app.scope.launch {
            val found = FileLinks.find(backend.calls(place.environmentId), place.folder, relative, chip.written, places())
            then(if (found == relative) chip else if (LinkPaths.isAbsolute(found)) FileChip(found, null) else FileChip(place.folder.replace('\\', '/').trimEnd('/') + "/" + found, found))
        }
    }

    /** The machine's own copy, fetched anew. */
    private fun fetched(place: Place, chip: FileChip, then: suspend (File) -> Unit) {
        val backend = app.phone?.backend ?: return
        val path = chip.relativePath ?: chip.fullPath ?: return
        app.scope.launch {
            app.overlays?.toast("Fetching the file…")
            backend.staying(place.environmentId) { CopyNote.during(context, chip.name, null) { seen -> backend.files.fetch(place.environmentId, place.resource(path), chip.name, again = true, seen = seen) { app.overlays?.toast(it) } } }?.let { then(it) }
        }
    }

    private fun saved(place: Place, chip: FileChip) {
        val path = chip.relativePath ?: chip.fullPath ?: return
        app.scope.launch { saveVideo(app, context, place.environmentId, place.resource(path), chip.name) }
    }

    private suspend fun save(file: File) {
        app.overlays?.toast(if (withContext(Dispatchers.IO) { savePicture(context, file) }) "Saved" else "Could not save image")
    }

    private fun share(file: File, type: String) = try {
        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, SharedFiles.uri(context, file)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        app.overlays?.toast("Nothing on this phone opens that")
    }
}
