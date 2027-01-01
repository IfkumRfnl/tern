// The words and their order are those of T3 Code packages/client-runtime/src/state/workspace.ts (deriveHomeEmptyState,
// deriveEmptyState, overallConnectionState) at 2fe9f932 (MIT, see NOTICE), over the machines as the inbox has them.
package dev.terncode.feature.inbox.model

import androidx.compose.runtime.Immutable

/** What the inbox says when it has no row to show. [addMachine]: no machine can be reached, so it offers to add one. */
@Immutable
data class HomeEmpty(val title: String, val detail: String, val loading: Boolean = false, val addMachine: Boolean = false)

/**
 * T3 `deriveHomeEmptyState`. [loaded]: a machine has sent its threads in this run; [anyThread]: there are threads, only
 * none to show (all settled or snoozed), which is Tern's own "All settled". Machines hidden from the inbox count as off.
 */
fun homeEmpty(environments: List<InboxEnvironment>, loaded: Boolean, projects: Int, anyThread: Boolean): HomeEmpty {
    val on = environments.filter { it.shown && it.isOn }
    val ready = on.any { it.link.status == LinkStatus.Online }
    val empty = when {
        environments.isEmpty() -> HomeEmpty("No environments connected", "Add an environment to load projects and start coding sessions.")
        on.isEmpty() -> HomeEmpty("Environments are off", "Tap Tern Code at the top and switch one on to see its threads.")
        on.isNotEmpty() && on.all { it.link.status == LinkStatus.Offline } && !loaded -> HomeEmpty(
            "Environment unavailable",
            on.firstNotNullOfOrNull { it.link.problem.ifEmpty { null } } ?: "The saved environment is offline. Check the URL or start the environment, then retry.",
        )
        !loaded && (ready || on.any { it.link.status == LinkStatus.Connecting }) ->
            HomeEmpty(if (ready) "Loading threads" else "Connecting to environment", "Loading projects and threads from the saved environment.", loading = true)
        projects == 0 && loaded -> HomeEmpty("No projects found", "The connected environment did not report any projects.")
        anyThread -> HomeEmpty("All settled", "New work shows up here.")
        else -> HomeEmpty("No threads yet", "Create a task to start a new coding runtime in one of your connected projects.")
    }
    return empty.copy(addMachine = !empty.loading && !ready)
}
