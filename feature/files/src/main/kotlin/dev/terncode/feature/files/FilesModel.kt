package dev.terncode.feature.files

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.terncode.calls.Answer
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.flag
import dev.terncode.calls.int
import dev.terncode.calls.list
import dev.terncode.calls.text
import dev.terncode.calls.trouble
import dev.terncode.calls.value
import dev.terncode.calls.words
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.coroutines.CoroutineContext

/** A folder of a machine that a thread or a project works in. */
@Immutable
data class Place(val environmentId: String, val folder: String, val threadId: String) {
    /** As `assets.createUrl` names a file of it. */
    fun resource(path: String): JsonObject = buildJsonObject {
        if (threadId.isNotEmpty()) {
            put("_tag", "media-file")
            put("threadId", threadId)
        } else {
            put("_tag", "draft-workspace-file")
            put("cwd", folder)
        }
        put("path", path)
        // As a download: of any type, not only what a browser would show.
        put("disposition", "attachment")
    }

    /** What of a path is inside the folder; null for one that leads out of it. */
    fun inside(path: String): String? {
        val p = path.replace('\\', '/')
        val root = folder.replace('\\', '/').trimEnd('/')
        if (p.equals(root, ignoreCase = true)) return ""
        if (p.length > root.length && p.startsWith("$root/", ignoreCase = root.getOrNull(1) == ':')) return p.substring(root.length + 1)
        if (isAbsolute(path)) return null
        val out = ArrayList<String>()
        for (s in p.split('/')) when (s) {
            "", "." -> Unit
            ".." -> if (out.removeLastOrNull() == null) return null
            else -> out += s
        }
        return out.joinToString("/")
    }

    companion object {
        fun isAbsolute(path: String) = path.startsWith("/") || path.startsWith("\\\\") || Regex("^[A-Za-z]:[\\\\/].*").matches(path)
    }
}

@Immutable
data class Entry(val path: String, val folder: Boolean, val ignored: Boolean) {
    val name: String get() = path.substringAfterLast('/')
    val depth: Int get() = path.count { it == '/' }
}

@Immutable
data class Found(val path: String, val line: Int, val text: String)

/** The tree of a folder, opened as far as the user went, and what a search found. Main thread. */
@Stable
class FilesModel(val calls: MachineCalls, val place: Place, main: CoroutineContext = Dispatchers.Main.immediate) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + main)
    private val children = mutableStateMapOf<String, List<Entry>>()
    private val open = mutableStateMapOf<String, Boolean>()
    private var ofTree by mutableStateOf("")
    private var ofSearch by mutableStateOf("")

    /** What stands over what is shown: the tree, or what was found. */
    val words: String get() = if (names != null || lines != null) ofSearch else ofTree

    /** The search has no answer: that nothing was found is not known. */
    var isUnread by mutableStateOf(false)
        private set
    private var work by mutableIntStateOf(0)
    val busy: Boolean get() = work > 0

    var names by mutableStateOf<List<Entry>?>(null)
        private set
    var lines by mutableStateOf<List<Found>?>(null)
        private set
    var inContents by mutableStateOf(false)
        private set
    private var searching: Job? = null
    private var asked = ""

    init {
        load("")
    }

    /** What is on screen, folders first. */
    val shown: List<Entry>
        get() {
            val out = ArrayList<Entry>()
            fun add(folder: String) {
                for (e in children[folder].orEmpty()) {
                    out += e
                    if (e.folder && open[e.path] == true) add(e.path)
                }
            }
            add("")
            return out
        }
    val isLoaded: Boolean get() = children.containsKey("")

    fun isOpen(e: Entry): Boolean = open[e.path] == true

    fun toggle(e: Entry) {
        val on = !isOpen(e)
        open[e.path] = on
        if (on && !children.containsKey(e.path)) load(e.path)
    }

    /** Opens the folders down to [path], one inside the other, as a link to a folder asks. */
    fun reveal(path: String) {
        var at = ""
        for (part in path.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." }) {
            at = if (at.isEmpty()) part else "$at/$part"
            open[at] = true
            if (!children.containsKey(at)) load(at)
        }
    }

    fun reload() {
        if (names != null || lines != null) search(asked, inContents)
        for (folder in children.keys.toList()) load(folder)
        if (!isLoaded) load("")
    }

    private fun load(folder: String) {
        scope.launch {
            work++
            val answer = calls.ask("projects.listEntries", buildJsonObject {
                put("cwd", place.folder)
                put("directoryPath", folder)
            })
            work--
            val json = answer.value
            if (json == null) {
                ofTree = answer.trouble(calls.name).orEmpty()
                return@launch
            }
            ofTree = if (json.flag("truncated")) "There is more in here than is shown." else ""
            children[folder] = json.list("entries").map { Entry(it.words("path").replace('\\', '/').trimEnd('/'), it.text("kind") == "directory", it.flag("ignored")) }
                .filter { it.path.substringBeforeLast('/', "") == folder }
                .sortedWith(compareBy({ !it.folder }, { it.name.lowercase() }))
        }
    }

    fun search(query: String, contents: Boolean) {
        searching?.cancel()
        inContents = contents
        asked = query
        val q = query.trim()
        if (q.isEmpty()) {
            names = null
            lines = null
            return
        }
        searching = scope.launch {
            delay(WAIT)
            work++
            try {
                if (contents) readLines(query) else readNames(q)
            } finally {
                work--
            }
        }
    }

    private suspend fun readNames(q: String) {
        val answer = calls.ask("projects.searchEntries", buildJsonObject {
            put("cwd", place.folder)
            put("query", q.take(MOST_QUERY))
            put("limit", MOST_NAMES)
        })
        said(answer)
        names = answer.value.list("entries").map { Entry(it.words("path").replace('\\', '/').trimEnd('/'), it.text("kind") == "directory", it.flag("ignored")) }
        lines = null
    }

    private suspend fun readLines(q: String) {
        val answer = calls.ask("projects.searchContents", buildJsonObject {
            put("cwd", place.folder)
            put("query", q.take(MOST_QUERY))
            put("limit", MOST_LINES)
            put("caseSensitive", false)
            put("wholeWord", false)
            put("useRegex", false)
        }, 60_000)
        said(answer)
        lines = answer.value.list("matches").map { Found(it.words("path").replace('\\', '/'), it.int("lineNumber"), it.words("lineContent").trim().take(300)) }
        names = null
    }

    private fun said(answer: Answer) {
        isUnread = answer !is Answer.Given
        ofSearch = answer.trouble(calls.name) ?: if (answer.value.flag("truncated")) "There are more than are shown. A longer word finds fewer." else ""
    }

    override fun close() = scope.cancel()

    private companion object {
        const val WAIT = 250L
        const val MOST_QUERY = 200
        const val MOST_NAMES = 200
        const val MOST_LINES = 200
    }
}
