// The tracked folders of a project for a new worktree follow T3 Code apps/mobile/src/state/use-worktree-repository-choices.ts
// (`workspace.listFolders` only for a project that tracks folders) at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.calls.list
import dev.terncode.calls.maybe
import dev.terncode.calls.text
import dev.terncode.calls.value
import dev.terncode.calls.words
import dev.terncode.feature.composer.newthread.RepoChoice
import dev.terncode.feature.composer.newthread.Repositories
import dev.terncode.feature.composer.newthread.TrackedFolder
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The Git folders each project tracks, as its machine last said them. [changed] hears a new answer, on any thread. */
internal class RepoFolders(private val backend: Backend, private val changed: () -> Unit) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val read = ConcurrentHashMap<String, List<RepoChoice>>()
    private val asking = ConcurrentHashMap.newKeySet<String>()

    /** Whether the project tracks folders at all: one that does not is asked nothing. */
    fun tracks(environmentId: String, projectId: String): Boolean =
        backend.projectList.value.any { it.environmentId == environmentId && it.id == projectId && it.folders.isNotEmpty() }

    /** Null while unknown. */
    operator fun get(environmentId: String, projectId: String): List<RepoChoice>? = read["$environmentId/$projectId"]

    /** Asks once per project and process, while its machine is there; asked again by [look] with [again]. */
    fun look(environmentId: String, projectId: String, root: String, again: Boolean = false) {
        val key = "$environmentId/$projectId"
        if (!tracks(environmentId, projectId) || (!again && read.containsKey(key)) || !asking.add(key)) return
        scope.launch {
            try {
                val answer = backend.calls(environmentId).ask("workspace.listFolders", buildJsonObject { put("projectId", projectId) }).value ?: return@launch
                val folders = answer.list("folders").map { TrackedFolder(it.words("path"), it.words("name"), it.text("state") == "git", it.maybe("hasCommits") != false) }
                read[key] = Repositories.choices(folders.filter { it.path.isNotEmpty() }, root)
                changed()
            } finally {
                asking.remove(key)
            }
        }
    }
}
