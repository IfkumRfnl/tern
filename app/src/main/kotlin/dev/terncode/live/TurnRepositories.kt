// Ported from T3 Code packages/client-runtime/src/state/threadRepositories.ts (deriveTurnRepositoryChanges, turnChanges,
// relativeFolderPath) at bd8b92385 (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.protocol.model.Checkpoint
import dev.terncode.protocol.model.CheckpointScope

/** What a turn changed in the repositories beside its thread's own folder, from their checkpoints. Pure. */
internal object TurnRepositories {
    /**
     * [folder]: from the thread's, null when that is not known. [isUnlisted]: it changed, but there is nothing to compare
     * with from before the turn (T3 `baselineMissing`).
     */
    class Changes(val name: String, private val path: String, val folder: String?, val files: List<String>, val count: Int, val isUnlisted: Boolean) {
        internal val order get() = name + "\u0000" + path
    }

    /** By run, by name and then path. A server without repositories in its checkpoints gives none. */
    fun of(checkpoints: List<Checkpoint>, scopes: List<CheckpointScope>): Map<String, List<Changes>> {
        if (scopes.none { it.repositoryPath != null }) return emptyMap()
        val byId = scopes.associateBy { it.id }
        val without = checkpoints.filter { it.status == "missing" }.mapTo(HashSet()) { it.scopeId to it.ordinalWithinScope + 1 }
        val all = LinkedHashMap<String, MutableList<Changes>>()
        for (c in checkpoints) {
            val run = c.runId ?: continue
            val scope = byId[c.scopeId] ?: continue
            val path = scope.repositoryPath ?: continue
            if (c.status != "ready") continue
            val isUnlisted = c.files.isEmpty() && (c.scopeId to c.ordinalWithinScope) in without
            if (c.files.isEmpty() && !isUnlisted) continue
            val folder = scope.parentScopeId?.let(byId::get)?.let { relative(it.cwd, scope.cwd) }
            all.getOrPut(run) { ArrayList() } += Changes(nameOf(scope), path, folder, c.files.map { inside(folder, it.path) }, c.filesTotal?.count ?: c.files.size, isUnlisted)
        }
        for (list in all.values) list.sortBy { it.order }
        return all
    }

    /** T3 `threadChangedRepositories`: those a thread changed, by name and folder, the last one first; one without a turn's checkpoint yet last, by name. */
    fun changed(checkpoints: List<Checkpoint>, scopes: List<CheckpointScope>): List<Pair<String, String>> {
        val last = checkpoints.filter { it.runId != null }.groupBy { it.scopeId }.mapValues { (_, all) -> all.maxOf { it.ordinalWithinScope } }
        return scopes.filter { it.repositoryPath != null }.sortedWith(compareBy({ nameOf(it) }, { it.repositoryPath })).sortedByDescending { last[it.id] ?: -1 }.map { nameOf(it) to it.cwd }
    }

    private fun nameOf(scope: CheckpointScope) = scope.label ?: scope.cwd.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\')

    /** As the turn's diff names it. */
    private fun inside(folder: String?, path: String) = if (folder.isNullOrEmpty() || folder == ".") path else "$folder/$path"

    internal fun relative(from: String, to: String): String? {
        val a = segments(from) ?: return null
        val b = segments(to) ?: return null
        if (a.first != b.first) return null
        val n = a.second.zip(b.second).takeWhile { (x, y) -> x.equals(y, ignoreCase = a.first != "/") }.size
        return (List(a.second.size - n) { ".." } + b.second.drop(n)).joinToString("/")
    }

    /** The root of an absolute path, and the folders under it. */
    private fun segments(path: String): Pair<String, List<String>>? {
        val p = path.replace('\\', '/')
        val root = when {
            path.startsWith("/") -> "/"
            p.length >= 2 && p[1] == ':' -> p.substring(0, 2).lowercase()
            p.startsWith("//") -> "//"
            else -> return null
        }
        return root to p.substring(root.length).split('/').filter { it.isNotEmpty() && it != "." }
    }
}
