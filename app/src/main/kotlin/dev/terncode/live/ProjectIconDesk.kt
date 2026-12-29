package dev.terncode.live

import android.graphics.ImageDecoder
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import dev.terncode.calls.MachineCalls
import dev.terncode.design.project.ProjectIcon
import dev.terncode.design.project.ProjectIcons
import dev.terncode.design.project.ProjectMark
import dev.terncode.design.project.SvgPicture
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Projects' favicons, as T3 finds them in a project's folder (`assets.createUrl` with a `project-favicon`). What the phone
 * has is shown at once; each machine is asked once per process, a little after the connection, so it never stands in the
 * way of the rows. SVG is drawn by our own reader (design-system SvgPicture).
 */
internal class ProjectIconDesk(folder: File, private val calls: (String) -> MachineCalls) : ProjectIcons.Source {
    private val files = IconFiles(folder)

    /** Asked for in draw: a name is a hash, which is not made for every frame. */
    private val places = ConcurrentHashMap<ProjectMark, IconFiles.Place>()

    private fun place(mark: ProjectMark): IconFiles.Place =
        places[mark]?.takeIf(files::isCurrent) ?: files.place(mark.environmentId, mark.root, mark.favicon).also { places[mark] = it }

    /** Read in draw: an icon that arrives draws the rows again. Written on the main thread only. */
    private val shown = mutableStateMapOf<String, ProjectIcon>()
    private val asked = ConcurrentHashMap.newKeySet<String>()
    /** One quiet thread: what the phone keeps is read beside the first frame, not in its way (2026-12-02: ten at once cost 0.3 s of it). */
    private val scope = CoroutineScope(SupervisorJob() + java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "tern-icons").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }.asCoroutineDispatcher())
    private val turns = Semaphore(TURNS)
    private val main = Handler(Looper.getMainLooper())

    override fun icon(mark: ProjectMark): ProjectIcon? {
        val place = place(mark)
        shown[place.key]?.let { return it }
        if (asked.add(place.key)) scope.launch { load(mark, place) }
        return null
    }

    private suspend fun load(mark: ProjectMark, place: IconFiles.Place) {
        if (!files.open(place)) {
            // Forgotten just now: paired again, it is asked for again.
            asked -= place.key
            return
        }
        (decode(place.marked)?.let { ProjectIcon(it.bitmap, isMark = true) } ?: decode(place.plain))?.let { show(place, it) }
        delay(AFTER_CONNECTING)
        turns.withPermit {
            if (!files.open(place)) return
            val part = place.scratch()
            val resource = buildJsonObject {
                put("_tag", "project-favicon")
                put("cwd", mark.root)
                mark.favicon?.let { put("path", it) }
            }
            val isThere = runCatching { calls(mark.environmentId).fetch(resource, part) }.getOrDefault(false)
            if (!isThere) {
                part.delete()
                return
            }
            val icon = decode(part)
            part.delete()
            if (icon == null) return
            // Kept small: a favicon of 1024 px is read again at every start otherwise.
            val small = place.scratch()
            val kept = runCatching { small.outputStream().use { icon.bitmap.asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) } }.getOrDefault(false)
            if (kept) files.keep(place, small, icon.isMark) else small.delete()
            show(place, icon)
        }
    }

    /** Not what comes after its machine was forgotten. */
    private fun show(place: IconFiles.Place, icon: ProjectIcon) = main.post { if (files.isCurrent(place)) shown[place.key] = icon }

    fun clear() {
        files.clear()
        main.post { shown.clear() }
        asked.clear()
    }

    /** The machine is taken off the phone. Paired again, it is asked anew. Not on the main thread. */
    fun forget(environmentId: String) {
        files.forget(environmentId)
        val mine = files.prefix(environmentId)
        main.post { shown.keys.filter { it.startsWith(mine) }.forEach(shown::remove) }
        asked.removeAll { it.startsWith(mine) }
        places.keys.removeAll { it.environmentId == environmentId }
    }

    private companion object {
        const val TURNS = 3
        const val AFTER_CONNECTING = 1_500L
        const val SIDE = 128
        // T3 5ba0e7a90: an icon too large for the cache is still shown. Only the small picture drawn from it is kept, so the bound
        // is T3's for what is read at all (PROJECT_FAVICON_MAX_SOURCE_BYTES).
        const val MOST_SVG = 4 * 1024 * 1024
        private val COLOURED = Regex("#[0-9a-fA-F]{3,8}\\b|rgba?\\(|hsla?\\(|url\\(")

        /** Null for what is no picture this phone can read. */
        fun decode(file: File): ProjectIcon? = try {
            if (!file.exists() || file.length() == 0L) null
            else if (looksLikeSvg(file)) file.takeIf { it.length() <= MOST_SVG }?.readText()?.let { text ->
                // Drawn in currentColor and nothing else: a mark in the colour of the text.
                val isMark = text.contains("currentColor", ignoreCase = true) && !COLOURED.containsMatchIn(text)
                SvgPicture.render(text, SIDE)?.let { ProjectIcon(it.asImageBitmap(), isMark) }
            }
            else ProjectIcon(ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                val scale = SIDE.toFloat() / maxOf(info.size.width, info.size.height)
                if (scale < 1) decoder.setTargetSize(maxOf(1, (info.size.width * scale).toInt()), maxOf(1, (info.size.height * scale).toInt()))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }.asImageBitmap(), isMark = false)
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }

        fun looksLikeSvg(file: File): Boolean {
            val head = file.inputStream().use { s -> ByteArray(256).let { b -> String(b, 0, maxOf(0, s.read(b))) } }.trimStart()
            return head.startsWith("<svg", ignoreCase = true) || head.startsWith("<?xml", ignoreCase = true)
        }
    }
}
