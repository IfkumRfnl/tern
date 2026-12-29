// The home list's filter is ported from T3 Code apps/mobile/src/features/home/home-list-options.ts, home-list-filter-menu.ts
// and packages/client-runtime/src/state/homeProjectScopes.ts, projectGrouping.ts (repository grouping) at 678a906e (MIT, see NOTICE).
package dev.terncode.feature.inbox.model

import androidx.compose.runtime.Immutable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The home list narrowed to one machine and one project, kept on the phone (T3 `threadListFilters`). Null is all. */
@Immutable
data class ListFilter(val environmentId: String? = null, val projectKey: String? = null)

/** One choice of the project filter: projects of one repository on every machine are one (T3's default grouping). */
@Immutable
data class ProjectChoice(val key: String, val name: String, val members: Set<Pair<String, String>>)

/** Pure. */
object ListFilters {
    /** T3 `repositoryGroupingKeyOf`: the origin's key if the repository has one, else its own. Null without an identity. */
    fun repositoryKey(identity: JsonElement?): String? {
        val o = identity as? JsonObject ?: return null
        fun key(of: JsonObject?) = (of?.get("canonicalKey") as? JsonPrimitive)?.content?.trim()?.takeIf { it.isNotEmpty() && '\u0000' !in it }
        return key(o["origin"] as? JsonObject) ?: key(o)
    }

    /** Where in its repository a project stands: empty at the root, null when that is not known (T3 `deriveRepositoryRelativeProjectPath`). */
    fun repositoryFolder(identity: JsonElement?, workspaceRoot: String): String? {
        fun plain(path: String) = path.trim().replace('\\', '/').trimEnd('/')
        val root = plain(((identity as? JsonObject)?.get("rootPath") as? JsonPrimitive)?.content.orEmpty())
        val here = plain(workspaceRoot)
        val isWindows = here.getOrNull(1) == ':' || here.startsWith("//")
        return when {
            root.isEmpty() || here.isEmpty() -> null
            here.equals(root, isWindows) -> ""
            here.startsWith("$root/", isWindows) -> here.substring(root.length + 1)
            else -> null
        }
    }

    /** The machines to choose from: those shown, pinned ones first, by name (T3 `homeListFilterEnvironments`, #49354). */
    fun machines(state: InboxState): List<InboxEnvironment> = state.environments.filter { it.shown }.sortedWith(compareBy({ !it.pinned }, { it.name.lowercase() }))

    /** The machine of [filter] while it is there to choose; else all. */
    fun machine(state: InboxState, filter: ListFilter): String? = filter.environmentId?.takeIf { id -> machines(state).any { it.id == id } }

    /** The projects of [environmentId] (or of all), one per repository, the latest at work first. */
    fun projects(state: InboxState, environmentId: String?): List<ProjectChoice> {
        val latest = HashMap<Pair<String, String>, Long>()
        for (s in state.sections) for (r in s.rows) {
            val k = r.project.environmentId to r.project.id
            latest[k] = maxOf(latest[k] ?: 0, r.time.activityAt)
        }
        val shown = state.environments.filter { it.shown }.mapTo(HashSet()) { it.id }
        return state.projects.filter { (environmentId == null || it.environmentId == environmentId) && it.environmentId in shown }
            .groupBy { keyOf(it) }
            .map { (key, all) -> ProjectChoice(key, if (key == SCRATCH) "No project" else all.first().name, all.mapTo(HashSet()) { it.environmentId to it.id }) to all.maxOf { latest[it.environmentId to it.id] ?: 0 } }
            .sortedWith(compareByDescending<Pair<ProjectChoice, Long>> { it.second }.thenBy { it.first.name.lowercase() })
            .map { it.first }
    }

    /** Every machine's scratch project is the one "No project" (T3 `SCRATCH_PROJECT_SCOPE_KEY`, `groupScratchProjects`). */
    fun keyOf(p: RowProject): String = if (p.mark?.isScratch == true) SCRATCH else p.group.ifEmpty { "${p.environmentId}:${p.id}" }

    private const val SCRATCH = "scratch"

    /**
     * The list as the filter has it: rows of other machines and projects leave every section and its count. A project that
     * is not there to choose reads as all projects (T3 `resolveHomeProjectFilterScope`). Unsent tasks stay, as in T3.
     */
    fun apply(state: InboxState, filter: ListFilter): InboxState {
        val machine = machine(state, filter)
        val project = filter.projectKey?.let { k -> projects(state, machine).firstOrNull { it.key == k } }
        if (machine == null && project == null) return state
        val keeps = { k: ThreadKey, p: RowProject? ->
            (machine == null || k.environmentId == machine) && (project == null || (p != null && (p.environmentId to p.id) in project.members))
        }
        val sections = state.sections.mapNotNull { s ->
            val rows = s.rows.filter { keeps(it.key, it.project) }
            if (rows.size == s.rows.size) return@mapNotNull s
            val total = s.total - (s.rows.size - rows.size)
            if (rows.isEmpty() && (total <= 0 || s.bucket != Bucket.Settled)) null else InboxSection(s.bucket, rows, total)
        }
        val hits = state.messageHits?.let { h -> h.copy(threads = h.threads.filter { keeps(it.key, it.row?.project ?: rowProject(state, it.key)) }) }
        return state.with(sections = sections, messageHits = hits)
    }

    /**
     * T3's "Working section" off: threads at work stay in the active list, ordered by time with it, pinned ones first.
     * They keep their status; only where they stand changes.
     */
    fun foldWorking(state: InboxState): InboxState {
        val working = state.sections.firstOrNull { it.bucket == Bucket.Working } ?: return state
        val recent = state.sections.firstOrNull { it.bucket == Bucket.Recent }
        val rows = (recent?.rows.orEmpty() + working.rows).sortedWith(
            compareByDescending<InboxRow> { it.place.pinned }.thenByDescending { if (it.bucket == Bucket.Working) it.time.activityAt else it.place.sortKey }.thenBy { it.key.threadId },
        )
        val merged = InboxSection(Bucket.Recent, rows, (recent?.total ?: 0) + working.total)
        val sections = state.sections.filter { it.bucket != Bucket.Working && it.bucket != Bucket.Recent }.toMutableList()
        sections.add(sections.indexOfFirst { it.bucket > Bucket.Recent }.let { if (it < 0) sections.size else it }, merged)
        return state.with(sections = sections)
    }

    /** The home list as it is shown: narrowed by [filter], Working folded in unless it has a section, in thread groups. */
    fun listed(state: InboxState, filter: ListFilter, workingSection: Boolean): InboxState =
        ThreadGroups.apply(apply(state, filter).let { if (workingSection) it else foldWorking(it) })

    private fun rowProject(state: InboxState, key: ThreadKey): RowProject? =
        state.sections.firstNotNullOfOrNull { s -> s.rows.firstOrNull { it.key == key }?.project }
}
