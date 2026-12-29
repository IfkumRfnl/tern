// Ported from T3 Code packages/client-runtime/src/state/threadRepositories.ts (worktreeRepositoryChoices,
// resolveWorktreeRepositorySelection, relativeFolderPath) and packages/contracts/src/workspaceFolders.ts
// (TASK_FOLDER_DEFAULT_REPOSITORIES_MAX) at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.feature.composer.newthread

import androidx.compose.runtime.Immutable

/** A tracked Git folder a new worktree can take. [path] is what the launch names; [relative] is set when it sits inside the project. */
@Immutable
data class RepoChoice(val path: String, val name: String, val relative: String? = null)

/** A tracked folder as `workspace.listFolders` says it. */
data class TrackedFolder(val path: String, val name: String, val isGit: Boolean, val hasCommits: Boolean = true)

/**
 * Which repositories a new worktree takes. [choices] null: still being read. [send] null: the user has not chosen, and the server
 * applies its own default.
 */
@Immutable
data class RepoSelection(val choices: List<RepoChoice>?, val selected: List<String>, val label: String, val needsChoice: Boolean, val send: List<String>?)

object Repositories {
    /** The server takes all of them up to this many, none above. */
    const val DEFAULT_MOST = 8

    /** The project's Git folders that have something to check out, in the project's order. */
    fun choices(folders: List<TrackedFolder>, projectRoot: String): List<RepoChoice> = folders.filter { it.isGit && it.hasCommits }.map { f ->
        RepoChoice(f.path, f.name, relativeInside(projectRoot, f.path))
    }

    fun select(choices: List<RepoChoice>?, chosen: List<String>?): RepoSelection {
        if (choices == null) return RepoSelection(null, chosen.orEmpty(), "Repositories", false, chosen)
        val all = choices.size <= DEFAULT_MOST
        val wanted = chosen?.toSet()
        val selected = choices.filter { if (wanted == null) all else it.path in wanted }.map { it.path }
        val needsChoice = chosen == null && !all
        val label = when {
            needsChoice -> "Choose repositories"
            selected.isEmpty() -> "No repositories"
            selected.size != 1 && selected.size == choices.size -> "All repositories"
            selected.size == 1 -> "1 repository"
            else -> "${selected.size} repositories"
        }
        return RepoSelection(choices, selected, label, needsChoice, if (chosen == null) null else selected)
    }

    /** [path] from [root], `/`-separated, when it is inside it and not the root itself; null otherwise. */
    internal fun relativeInside(root: String, path: String): String? {
        val from = segments(root) ?: return null
        val to = segments(path) ?: return null
        if (from.first != to.first || to.second.size <= from.second.size) return null
        val caseless = from.first != "/"
        val inside = from.second.indices.all { i -> from.second[i].equals(to.second[i], ignoreCase = caseless) }
        return if (inside) to.second.drop(from.second.size).joinToString("/") else null
    }

    /** The root (`/`, `\` or a drive) and the names; null for a path that is not absolute. */
    private fun segments(path: String): Pair<String, List<String>>? {
        if (path.startsWith("/")) return "/" to path.split('/').filter { it.isNotEmpty() }
        val parts = path.replace('\\', '/').split('/').filter { it.isNotEmpty() }
        if (path.startsWith("\\")) return "\\" to parts
        val drive = parts.firstOrNull()?.takeIf { Regex("^[a-zA-Z]:$").matches(it) } ?: return null
        return drive.lowercase() to parts.drop(1)
    }
}
