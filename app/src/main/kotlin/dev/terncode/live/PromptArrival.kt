// What a `new?prompt=…&repo=…&pr=…&provider=…&model=…` link opens, after T3 Code
// apps/mobile/src/features/prompt-links/newTaskPromptLink.ts (resolveLink, openThread, openProjectDraft) at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.feature.composer.model.ModelSelection
import dev.terncode.feature.composer.model.RunSettings
import dev.terncode.feature.composer.newthread.ProjectRef
import dev.terncode.feature.composer.sync.ServerCatalog
import dev.terncode.feature.inbox.model.InboxRow
import dev.terncode.nav.Destination
import kotlinx.serialization.json.JsonArray

/** The provider and model a link asked for, until the new thread's composer has read them. Main thread. */
internal object PromptHandoff {
    @Volatile
    var model: Pair<String, String?>? = null

    /** That model on this machine (T3 `resolvePromptLinkModelSelection`); null: the user's default applies. */
    fun run(catalog: ServerCatalog, defaults: RunSettings): RunSettings? {
        val (provider, model) = this.model ?: return null
        val found = PromptLinks.model(catalog.whole["providers"] as? JsonArray ?: return null, provider, model) ?: return null
        return defaults.copy(model = ModelSelection(found.instanceId, found.model)).takeIf { catalog.catalog[it.model.key] != null }
    }
}

internal object PromptArrival {
    /** [query]: the link's raw query. Null: nothing opens, and [say] has said why. */
    fun open(query: String, backend: Backend, say: (String) -> Unit): Destination? {
        val link = PromptLinks.parse(query).getOrElse {
            say("Could not open link. ${it.message}")
            return null
        }
        val prompt = link.prompt
        val repository = link.repository
        PromptHandoff.model = link.provider?.let { it to link.model }
        val rows = backend.inbox.state.value.sections.flatMap { it.rows }
        val projects = repository?.let { r -> PromptLinks.projects(projectsByActivity(backend, rows), r) }.orEmpty()
        if (link.pull != null) {
            val thread = rows.filter { "${it.key.environmentId}/${it.project.id}" in projects && it.marks.pull?.number == link.pull }.maxByOrNull { it.time.activityAt }
            if (thread != null) {
                if (prompt != null) {
                    backend.give(thread.key, prompt.text)
                    say(PromptLinks.notice(prompt.hidden))
                }
                return Destination.Thread(thread.key.environmentId, thread.key.threadId)
            }
        }
        if (prompt != null) backend.giveNew(prompt.text)
        val first = projects.firstOrNull()
        if (repository != null && first == null) {
            say("You don't have ${repository.shown}. Pick a project, start without one, or add it: Add a project can clone it.")
            return Destination.NewThread()
        }
        val environmentId = first?.substringBefore('/')
        val unavailable = environmentId != null && link.provider != null && PromptLinks.model(providers(backend, environmentId), link.provider, link.model)?.exact != true
        // The pull request's branch is asked for by the new thread's screen; it says so if the machine does not know it.
        PullStart.wanted = if (environmentId != null && link.pull != null && repository != null) PullWanted(ProjectRef(environmentId, first.substringAfter('/')), repository.path, link.pull, repository.host.takeIf { it != LinkRepository.GITHUB }) else null
        if (prompt != null || link.pull != null) say(PromptLinks.notice(prompt?.hidden ?: 0, unavailable, link.pull.takeIf { PullStart.wanted == null }))
        return if (first == null) Destination.NewThread() else Destination.NewThread(environmentId, first.substringAfter('/'))
    }

    /** "machine/project" with the project's repository, the project last active first (T3 sorts so too). */
    private fun projectsByActivity(backend: Backend, rows: List<InboxRow>): List<Pair<String, RepositoryIdentity?>> {
        val last = HashMap<String, Long>()
        for (r in rows) {
            val id = "${r.key.environmentId}/${r.project.id}"
            if (r.time.activityAt > (last[id] ?: 0)) last[id] = r.time.activityAt
        }
        return backend.repositories.entries.sortedByDescending { last[it.key] ?: 0 }.map { it.key to RepositoryIdentity.of(it.value) }
    }

    private fun providers(backend: Backend, environmentId: String) = (backend.catalog(environmentId).whole["providers"] as? JsonArray).orEmpty()
}
