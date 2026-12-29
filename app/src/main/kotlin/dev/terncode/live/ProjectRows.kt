package dev.terncode.live

import dev.terncode.calls.flag
import dev.terncode.calls.items
import dev.terncode.calls.text
import dev.terncode.calls.words
import dev.terncode.feature.inbox.model.RowProject
import dev.terncode.feature.inbox.sync.ShellRows
import dev.terncode.feature.projects.Project
import dev.terncode.feature.projects.Tracked
import dev.terncode.protocol.model.RawJson
import dev.terncode.protocol.model.ShellProject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Project ids belong to one machine. Replace its entire set together so removed projects leave no paths or icons. */
internal class ProjectRows(private val current: (Machine) -> Boolean) {
    private class Entry(val row: RowProject, val project: Project, val repository: String?)

    @Volatile
    private var machines = emptyMap<String, Map<String, Entry>>()
    private val flow = MutableStateFlow<List<Project>>(emptyList())
    val all: StateFlow<List<Project>> get() = flow

    /** The raw repository identities by machine/project, for matching links. */
    @Volatile
    var repositories = emptyMap<String, String>()
        private set

    fun row(environmentId: String, id: String): RowProject? = machines[environmentId]?.get(id)?.row

    fun path(environmentId: String, id: String): String = machines[environmentId]?.get(id)?.project?.folder.orEmpty()

    fun replace(machine: Machine, source: List<ShellProject>) {
        val entries = source.associate { p ->
            val row = ShellRows.project(machine.id, p)
            p.id to Entry(row, projectOf(row, p), p.repositoryIdentity?.text)
        }
        synchronized(this) {
            // A final update from a removed or replaced connection can arrive after its removal.
            if (current(machine)) publish(machines + (machine.id to entries))
        }
    }

    @Synchronized
    fun forget(environmentId: String) = publish(machines - environmentId)

    private fun publish(next: Map<String, Map<String, Entry>>) {
        machines = next
        val projects = ArrayList<Project>()
        repositories = buildMap {
            for ((env, entries) in next) for ((id, entry) in entries) {
                projects += entry.project
                entry.repository?.let { put("$env/$id", it) }
            }
        }
        flow.value = projects
    }
}

private fun projectOf(row: RowProject, p: ShellProject): Project {
    val repository = p.repositoryIdentity.tree()
    return Project(
        row.environmentId, p.id, p.title, p.workspaceRoot, repository.text("webUrl") ?: repository.text("displayName").orEmpty(), p.pinnedAt != null, p.archivedAt != null, p.projectIcon.tree() as? JsonObject,
        p.scripts.tree().items.mapNotNull { it as? JsonObject }, p.trackedFolders.tree().items.map { Tracked(it.words("path"), it.words("name"), it.flag("discovered")) },
        row.mark,
        p.defaultModelSelection?.takeIf { it.model.isNotEmpty() }?.let { m ->
            buildJsonObject {
                put("instanceId", m.instanceId)
                put("model", m.model)
                m.options.tree()?.let { put("options", it) }
            }
        },
    )
}

private fun RawJson?.tree(): JsonElement? = this?.let { runCatching { it.parse() }.getOrNull() }
