// Which project of a machine fits is ported from T3 Code apps/mobile/src/features/threads/new-task-project-selection.ts
// (resolveEnvironmentProjectMatch) at cce10d1cf (MIT, see NOTICE).
package dev.terncode.feature.composer.newthread

import androidx.compose.runtime.Immutable
import dev.terncode.design.project.ProjectMark
import dev.terncode.feature.composer.model.ComposerSource
import dev.terncode.feature.composer.model.OutgoingMessage
import kotlinx.coroutines.flow.StateFlow

/** The draft of a new thread. [composer] follows the machine of the chosen project: its models, its commands. */
interface NewThreadSource {
    val state: StateFlow<NewThreadState>
    val composer: ComposerSource

    /** Main thread, returns at once; the change is in [state] when it returns. */
    fun dispatch(action: NewThreadAction)

    /** The user is about to start it: the project stays what it is. False: not everything in the field is on its machine. Main thread. */
    fun settle(): Boolean = true

    /** Starts the thread. Its id is made here and now, so it can be opened before the machine has answered. */
    fun launch(message: OutgoingMessage): ThreadRef
}

@Immutable
data class ThreadRef(val environmentId: String, val threadId: String)

@Immutable
data class ProjectRef(val environmentId: String, val projectId: String)

enum class MachineIcon { Desktop, Laptop, Cloud, Server }

/** [about] is `LAN · 4 ms` or `Offline`. */
@Immutable
data class MachineChoice(val id: String, val name: String, val icon: MachineIcon, val online: Boolean, val about: String)

/** [repository]: what it is a checkout of, empty when not known; [folder]: where in it. */
@Immutable
data class ProjectChoice(val ref: ProjectRef, val name: String, val letter: String, val tint: Int, val path: String, val mark: ProjectMark? = null, val repository: String = "", val folder: String? = null) {
    val badge: ProjectMark get() = mark ?: ProjectMark(ref.environmentId, "", null, letter, tint)
}

/** [worktree] makes a new one from [base]; without it the thread works in the checkout that is there. */
@Immutable
data class NewThreadState(
    val projects: List<ProjectChoice> = emptyList(),
    val machines: List<MachineChoice> = emptyList(),
    val project: ProjectRef? = null,
    val worktree: Boolean = true,
    val base: String = "",
    val branches: List<String> = emptyList(),
    /** False: no branches and no worktrees. */
    val isRepo: Boolean = true,
    /** A new worktree starts from the remote's branch (T3 "Start from remote"); the project's setting until the user turns it. */
    val fromRemote: Boolean = false,
    /** The tracked repositories a new worktree takes; null when the project tracks none. */
    val repositories: RepoSelection? = null,
    /** The worktree of a pull request is made for it when it is sent (a `pr` link); [base] is its branch then. */
    val pull: Int? = null,
) {
    val chosen: ProjectChoice? get() = projects.firstOrNull { it.ref == project }
    val machine: MachineChoice? get() = project?.let { p -> machine(p.environmentId) }

    fun machine(id: String): MachineChoice? = machines.firstOrNull { it.id == id }
}

sealed interface NewThreadAction {
    /** Only a choice in this composer's project or machine picker can move an existing file to another machine. */
    data class PickProject(val ref: ProjectRef, val moveFiles: Boolean = false) : NewThreadAction
    data object AddProject : NewThreadAction
    data object NoProject : NewThreadAction
    data class SetWorktree(val on: Boolean) : NewThreadAction
    data class SetBase(val branch: String) : NewThreadAction
    data class SetFromRemote(val on: Boolean) : NewThreadAction
    /** [paths] null with [again]: read the project's folders anew (the picker opens), the choice stays. */
    data class SetRepositories(val paths: List<String>?, val again: Boolean = false) : NewThreadAction
}

/** The projects whose name or machine holds [query], in their own order. */
fun findProjects(state: NewThreadState, query: String): List<ProjectChoice> {
    val q = query.trim()
    if (q.isEmpty()) return state.projects
    return state.projects.filter { p ->
        "${p.name} ${state.machine(p.ref.environmentId)?.name.orEmpty()}".contains(q, ignoreCase = true)
    }
}

/**
 * What choosing a machine leads to: the same project there, by its repository and the folder in it, then by the repository,
 * the folder's name, its own name; else the first. Two known repositories that differ are never the same project. Null when
 * the machine has none. An offline one's thread waits for it (T3 B1).
 */
fun projectOn(state: NewThreadState, machine: MachineChoice): ProjectRef? {
    val there = state.projects.filter { it.ref.environmentId == machine.id }
    val from = state.chosen ?: return there.firstOrNull()?.ref
    val same = there.filter { from.repository.isNotEmpty() && it.repository == from.repository }
    val maybe = there.filter { from.repository.isEmpty() || it.repository.isEmpty() }
    val leaf = leafOf(from.path)
    val found = from.folder?.let { f -> same.firstOrNull { it.folder == f } ?: same.firstOrNull { it.folder.equals(f, ignoreCase = true) && (isWindows(it.path) || isWindows(from.path)) } }
        ?: same.firstOrNull()
        ?: leaf.takeIf { it.isNotEmpty() }?.let { l -> maybe.firstOrNull { leafOf(it.path) == l } }
        ?: maybe.firstOrNull { it.name == from.name }
        ?: there.firstOrNull()
    return found?.ref
}

private fun leafOf(path: String) = path.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\').takeIf { !it.endsWith(':') }.orEmpty()

private fun isWindows(path: String) = path.getOrNull(1) == ':' || path.startsWith("\\\\")

/** Sending needs a project on a machine this phone knows; an offline machine gets it when it is back, through the outbox. */
fun canLaunch(state: NewThreadState): Boolean = state.chosen != null && state.machine != null
