// Ported from T3 Code packages/client-runtime/src/state/shellReducer.ts at 58a4e59 (MIT, see NOTICE).
package dev.terncode.sync.shell

import dev.terncode.protocol.model.ShellProject
import dev.terncode.protocol.model.ShellProjectRemoved
import dev.terncode.protocol.model.ShellProjectUpdated
import dev.terncode.protocol.model.ShellSnapshot
import dev.terncode.protocol.model.ShellStreamItem
import dev.terncode.protocol.model.ShellThread
import dev.terncode.protocol.model.ShellThreadRemoved
import dev.terncode.protocol.model.ShellThreadUpdated
import dev.terncode.sync.list.Chunked
import dev.terncode.sync.list.IdIndex

/** Applies the shell stream. Belongs to the sync thread. One row costs the same in an inbox of 10 and of 1,000. */
internal class ShellReducer(initial: ShellData?) {
    var data: ShellData? = initial
        private set

    private val threads = IdIndex(ShellThread::id)
    private val projects = IdIndex(ShellProject::id)
    private val changedThreads = LinkedHashSet<String>()
    private val changedProjects = LinkedHashSet<String>()
    private var everything = false

    fun takeChanges(): ShellChange {
        if (!everything && changedThreads.isEmpty() && changedProjects.isEmpty()) return ShellChange.EMPTY
        val change = ShellChange(everything, LinkedHashSet(changedThreads), LinkedHashSet(changedProjects))
        changedThreads.clear()
        changedProjects.clear()
        everything = false
        return change
    }

    /** A full snapshot. Rows and projects that did not change stay the objects they were. */
    fun install(snapshot: ShellSnapshot) {
        val before = data
        val fresh = ShellData.of(snapshot)
        threads.clear()
        projects.clear()
        everything = true
        data = if (before == null) fresh else fresh.with(threads = keptThreads(before, fresh), projects = keptProjects(before, fresh))
    }

    private fun keptThreads(before: ShellData, fresh: ShellData): Chunked<ShellThread> {
        val known = before.threads.associateBy { it.id }
        val rows = fresh.threads.map { row -> known[row.id]?.takeIf { it.sameContent(row) } ?: row }
        return if (rows.size == before.threads.size && rows.indices.all { rows[it] === before.threads[it] }) before.threads else Chunked.of(rows)
    }

    private fun keptProjects(before: ShellData, fresh: ShellData): Chunked<ShellProject> {
        val known = before.projects.associateBy { it.id }
        val rows = fresh.projects.map { project ->
            val prior = known[project.id]
            val merged = withKnownIdentity(prior, project)
            if (prior != null && prior.sameContent(merged)) prior else merged
        }
        return if (rows.size == before.projects.size && rows.indices.all { rows[it] === before.projects[it] }) before.projects else Chunked.of(rows)
    }

    /** Identities are found out later than the rest. A value without one keeps the one known for the same folder. */
    private fun withKnownIdentity(prior: ShellProject?, next: ShellProject): ShellProject =
        if (next.repositoryIdentity == null && prior?.repositoryIdentity != null && prior.workspaceRoot == next.workspaceRoot) next.withIdentity(prior.repositoryIdentity) else next

    /**
     * The second snapshot of a connection only fills in what projects are: it has no threads, removes nothing and moves no
     * cursor. The [roots] it names are resolved, whatever it says about them.
     */
    fun enrich(snapshot: ShellSnapshot, roots: List<String>) {
        val before = data ?: return install(snapshot)
        val fresh = snapshot.projects.associateBy { it.id }
        val resolved = roots.toHashSet()
        var list = before.projects
        for (at in list.indices) {
            val project = list[at]
            val candidate = fresh[project.id] ?: continue
            if (candidate.workspaceRoot != project.workspaceRoot || candidate.repositoryIdentity == project.repositoryIdentity) continue
            if (project.workspaceRoot !in resolved && project.repositoryIdentity != null) continue
            list = list.with(at, project.withIdentity(candidate.repositoryIdentity))
            changedProjects += project.id
        }
        if (list !== before.projects) data = before.with(projects = list)
    }

    /** The cursor moves on to [through] without a row changing; false when it is not ahead (T3 #49735). */
    fun advance(through: Long): Boolean {
        val before = data ?: return false
        if (through <= before.sequence) return false
        data = before.with(sequence = through)
        return true
    }

    /** False when the value is older than what is there, or of a kind that is not about rows. */
    fun apply(item: ShellStreamItem): Boolean {
        val before = data ?: return false
        val sequence = when (item) {
            is ShellProjectUpdated -> item.sequence
            is ShellProjectRemoved -> item.sequence
            is ShellThreadUpdated -> item.sequence
            is ShellThreadRemoved -> item.sequence
            else -> return false
        }
        if (sequence <= before.sequence) return false
        val next = when (item) {
            is ShellProjectUpdated -> before.with(projects = withProject(before.projects, item.project))
            is ShellProjectRemoved -> before.with(projects = projects.without(before.projects, item.projectId, changedProjects))
            is ShellThreadUpdated ->
                if (item.location == "active") before.with(threads = withThread(before.threads, item.thread))
                // The archive is not here; a row that went there leaves.
                else before.with(threads = threads.without(before.threads, item.thread.id, changedThreads))
            is ShellThreadRemoved -> before.with(threads = threads.without(before.threads, item.threadId, changedThreads))
        }
        data = next.with(sequence = sequence)
        return true
    }

    private fun withThread(list: Chunked<ShellThread>, row: ShellThread): Chunked<ShellThread> {
        val at = threads.find(list, row.id)
        if (at >= 0 && list[at].sameContent(row)) return list
        changedThreads += row.id
        if (at >= 0) return list.with(at, row)
        threads.appended(row.id, list.size)
        return list + row
    }

    private fun withProject(list: Chunked<ShellProject>, project: ShellProject): Chunked<ShellProject> {
        val at = projects.find(list, project.id)
        changedProjects += project.id
        if (at >= 0) return list.with(at, withKnownIdentity(list[at], project))
        projects.appended(project.id, list.size)
        return list + project
    }

    private fun <T> IdIndex<T>.without(list: Chunked<T>, id: String, changed: MutableSet<String>): Chunked<T> {
        val at = find(list, id)
        if (at < 0) return list
        changed += id
        removed(id)
        return list.removed(at)
    }
}
