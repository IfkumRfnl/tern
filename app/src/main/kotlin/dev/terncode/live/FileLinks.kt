// Finding the file a link of a reply names is ported from T3 Code packages/client-runtime/src/workspaceBasenameLookup.ts
// (workspaceLinkLookupQuery, pickWorkspaceLinkMatch) and apps/mobile/src/features/threads/ThreadFeed.tsx
// (findFileLinkTarget), with pickProjectLinkMatch, pickCaseInsensitiveLinkMatch and findAgentReplyFile, at 8978e668a (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.calls.Answer
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.list
import dev.terncode.calls.text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** A file of the workspace as a search names it. */
internal class FoundEntry(val path: String, val isFile: Boolean)

/** Where a file is looked for that the thread's own workspace does not have. Asked for only then, and off the main thread. */
internal class LinkPlaces(
    /** The folders of the machine's other projects. */
    val projects: () -> List<String>,
    /** The folders the agent went into, the latest first. */
    val worked: () -> List<String>,
    /** The worktrees of the agents it started, the latest first. */
    val delegates: suspend () -> List<String>,
) {
    companion object {
        val NONE = LinkPlaces({ emptyList() }, { emptyList() }, { emptyList() })
    }
}

/** What a search of [root] found. */
internal class FoundIn(val root: String, val entries: List<FoundEntry>)

internal object FileLinks {
    /** What links led to, so a second tap does not look again. Not for long: files move. */
    private val known = object : LinkedHashMap<String, Pair<Long, String>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, String>>) = size > KEPT
    }
    private const val KEPT = 64
    private const val KEPT_MILLIS = 30_000L

    /** The most paths a machine tells of at once. */
    private const val BATCH = 64

    /** T3's WORKSPACE_BASENAME_LOOKUP_LIMIT. */
    private const val MOST = 25

    /** T3's AGENT_DIRECTORY_SEARCH_LIMIT. */
    private const val SEARCHED = 4

    /** Only a name: `Foo.kt`, not `src/Foo.kt`. */
    fun isName(relative: String): Boolean = relative.trim().let { it.isNotEmpty() && it != "." && it != ".." && '/' !in it && '\\' !in it }

    /** Whether a link so [written] is looked for at all: not a whole path, one from home or above the folder, or a folder. */
    fun isLookedFor(written: String): Boolean = exact(written).let { it.isNotEmpty() && query(it, "") != null }

    private fun exact(written: String) = written.trim().replace(Regex("^(?:\\.[\\\\/]+)+"), "")

    /** What to search for, or null when the link names its file exactly (absolute, `./`, `../`, `~/`, a folder). */
    fun query(relative: String, cwd: String): String? {
        val t = relative.trim()
        if (isAbsolute(t) || Regex("^(?:\\.{1,2}|~)[\\\\/]").containsMatchIn(t) || t.endsWith('/') || t.endsWith('\\')) return null
        if (isName(t)) return t
        return stripRepeated(t, cwd) ?: t
    }

    /** The one file the link names: by its name, past a repeated prefix of the folder, or as the end of a path. */
    fun pick(relative: String, cwd: String, entries: List<FoundEntry>): String? {
        val t = relative.trim()
        val files = entries.filter { it.isFile }
        if (isName(t)) {
            files.firstOrNull { nameOf(it.path) == t }?.let { return it.path }
            return files.filter { nameOf(it.path).equals(t, ignoreCase = true) }.singleOrNull()?.path
        }
        return stripped(t, cwd, entries) ?: endings(t, entries).singleOrNull()
    }

    private fun stripped(relative: String, root: String, entries: List<FoundEntry>): String? {
        val rest = stripRepeated(relative, root) ?: return null
        val fold = WINDOWS.containsMatchIn(root)
        fun key(p: String) = p.replace('\\', '/').let { if (fold) it.lowercase() else it }
        return entries.firstOrNull { it.isFile && key(it.path) == key(rest) }?.path
    }

    private fun endings(relative: String, entries: List<FoundEntry>): List<String> {
        val suffix = relative.replace('\\', '/')
        return entries.filter { e -> e.isFile && e.path.replace('\\', '/').let { it == suffix || it.endsWith("/$suffix") } }.map { it.path }
    }

    /**
     * The path inside [cwd] to open for [relative]: the one file a search finds, or [relative] itself. A path that is there
     * as it is written is never replaced by another file; a name is, unless it is a folder. Any failure keeps [relative].
     * When the workspace has none: the one file the machine's projects have, then the folders the agent worked in, then the
     * worktrees of its agents; then the path is a whole one. Last, on Windows, a path that differs only by its case.
     * One [written] with `./` is searched for nowhere, but a folder may have it as it is.
     */
    suspend fun find(calls: MachineCalls, cwd: String, relative: String, written: String, places: LinkPlaces): String = withContext(Dispatchers.Default) {
        if (!isLookedFor(written)) return@withContext relative
        val exact = exact(written) != written.trim()
        val key = "${calls.name}\n$cwd\n$relative\n$exact"
        val now = System.nanoTime() / 1_000_000
        synchronized(known) { known[key] }?.takeIf { now - it.first < KEPT_MILLIS }?.let { return@withContext it.second }
        val found = look(calls, cwd, relative, exact, places)
        if (found != relative) synchronized(known) { known[key] = now to found }
        found
    }

    private suspend fun look(calls: MachineCalls, cwd: String, relative: String, exact: Boolean, places: LinkPlaces): String {
        suspend fun searchIn(root: String) = FoundIn(root, if (exact) emptyList() else search(calls, root, query(relative, root) ?: relative).orEmpty())
        val own = searchIn(cwd)
        val here = pick(relative, cwd, own.entries)
        if (here == relative) return relative
        val others = if (here != null || exact) emptyList() else {
            val roots = places.projects().filter { it != cwd }.distinct()
            coroutineScope { roots.map { root -> async { searchIn(root) } }.awaitAll() }
        }
        val elsewhere = if (others.isEmpty()) null else pickAcross(relative, listOf(own) + others)
        val kind = (kinds(calls, listOf(LinkPaths.join(cwd, relative.trim()))) ?: return relative).firstOrNull()
        if (here != null) return if (if (isName(relative)) kind != "directory" else kind == null) here else relative
        // Another project's file never stands in for one that is here and that the search missed.
        if (kind != null) return relative
        if (elsewhere != null) return elsewhere
        val worked = places.worked().filter { it != cwd }
        return inFolders(calls, relative, worked, ::searchIn)
            ?: inFolders(calls, relative, places.delegates().filter { it != cwd && it !in worked }.take(BATCH), ::searchIn)
            ?: pickAnyCase(relative, cwd, own.entries, others) ?: relative
    }

    /** As it is written in one of [folders], the first that has it; else a bare name anywhere in the latest few. */
    private suspend fun inFolders(calls: MachineCalls, relative: String, folders: List<String>, searchIn: suspend (String) -> FoundIn): String? {
        if (folders.isEmpty()) return null
        val paths = folders.map { LinkPaths.join(it, relative.trim()) }
        kinds(calls, paths)?.indexOf("file")?.takeIf { it >= 0 }?.let { return paths.getOrNull(it) }
        if (!isName(relative)) return null
        for (folder in folders.take(SEARCHED)) pick(relative, folder, searchIn(folder).entries)?.let { return LinkPaths.join(folder, it) }
        return null
    }

    /**
     * The whole path of the one file a link names across projects; null when they name several. A project inside another lists
     * the same file again, which is still one.
     */
    fun pickAcross(relative: String, searches: List<FoundIn>): String? {
        val t = relative.trim()
        val matches = HashMap<String, String>()
        fun add(root: String, path: String) = LinkPaths.join(root, path).let { matches.putIfAbsent(if (LinkPaths.isWindows(it)) it.replace('/', '\\') else it, it) }
        if (!isName(t)) {
            for (s in searches) (stripped(t, s.root, s.entries)?.let(::listOf) ?: endings(t, s.entries)).forEach { add(s.root, it) }
            return matches.values.singleOrNull()
        }
        fun named(s: FoundIn) = s.entries.filter { it.isFile && nameOf(it.path).equals(t, ignoreCase = true) }
        val having = searches.filter { named(it).isNotEmpty() }
        // Where several have one of the name, each of them counts: the pick of one could hide another.
        if (having.size == 1) return pick(t, having[0].root, having[0].entries)?.let { LinkPaths.join(having[0].root, it) }
        for (s in having) for (e in named(s)) add(s.root, e.path)
        return matches.values.singleOrNull()
    }

    private suspend fun search(calls: MachineCalls, cwd: String, query: String): List<FoundEntry>? {
        val answer = calls.ask("projects.searchEntries", buildJsonObject {
            put("cwd", cwd)
            put("query", query)
            put("kind", "file")
            put("limit", MOST)
        }) as? Answer.Given ?: return null
        return answer.value.list("entries").mapNotNull { e -> e.text("path")?.let { FoundEntry(it, e.text("kind") != "directory") } }
    }

    /** `file`, `directory` or null for nothing there, of each path; null when the machine does not say. */
    private suspend fun kinds(calls: MachineCalls, paths: List<String>): List<String?>? {
        val answer = calls.ask("filesystem.getMetadata", buildJsonObject { putJsonArray("paths") { paths.forEach { add(JsonPrimitive(it)) } } }) as? Answer.Given
        return answer?.value?.list("entries")?.map { it.text("kind") }
    }

    /** The one file a path with a folder names when its case is not looked at, as Windows reads paths: here, else across [others]. */
    fun pickAnyCase(relative: String, cwd: String, entries: List<FoundEntry>, others: List<FoundIn> = emptyList()): String? {
        if (isName(relative)) return null
        val suffix = relative.trim().replace('\\', '/').lowercase()
        fun of(root: String, all: List<FoundEntry>) = if (!WINDOWS.containsMatchIn(root)) emptyList() else
            all.filter { e -> e.isFile && e.path.replace('\\', '/').lowercase().let { it == suffix || it.endsWith("/$suffix") } }.map { it.path }
        val own = of(cwd, entries)
        own.singleOrNull()?.let { return it }
        return (own.map { LinkPaths.join(cwd, it) } + others.flatMap { s -> of(s.root, s.entries).map { LinkPaths.join(s.root, it) } }).distinct().singleOrNull()
    }

    /** Agents cite paths relative to a package: `web/src/x.ts` in the folder `…/web`. */
    private fun stripRepeated(relative: String, cwd: String): String? {
        if (isAbsolute(relative)) return null
        val parts = relative.split(Regex("[\\\\/]+"))
        val folder = cwd.split(Regex("[\\\\/]+")).filter { it.isNotEmpty() }
        val fold = WINDOWS.containsMatchIn(cwd)
        for (count in minOf(folder.size, parts.size - 1) downTo 1) {
            val prefix = folder.takeLast(count)
            if (prefix.indices.all { prefix[it].equals(parts[it], ignoreCase = fold) }) return parts.drop(count).joinToString("/").ifEmpty { null }
        }
        return null
    }

    private fun nameOf(path: String) = path.substring(maxOf(path.lastIndexOf('/'), path.lastIndexOf('\\')) + 1)

    private fun isAbsolute(p: String) = p.startsWith('/') || p.startsWith('\\') || p.startsWith("~") || WINDOWS.containsMatchIn(p)

    private val WINDOWS = Regex("^[A-Za-z]:[\\\\/]")
}
