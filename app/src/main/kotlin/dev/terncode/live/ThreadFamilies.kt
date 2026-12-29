// Ported from T3 Code packages/client-runtime/src/state/threadSubagents.ts (isGoneChildSubagent), threadFamilies.ts
// (readWithFamily) and workspaceBasenameLookup.ts (agentDelegateWorktrees) at 8978e668a (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.calls.Answer
import dev.terncode.calls.at
import dev.terncode.calls.flag
import dev.terncode.calls.list
import dev.terncode.calls.text
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.protocol.model.ItemStatus
import dev.terncode.protocol.model.Subagent
import dev.terncode.sync.shell.ShellStatus
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The threads of one family: a machine may leave idle agents out of what it lists, and gives them when it is asked. */
internal object ThreadFamilies {
    const val METHOD = "orchestration.getThreadFamily"
    const val MILLIS = 5_000L

    fun question(threadId: String): JsonObject = buildJsonObject {
        put("threadId", threadId)
        put("compactShell", true)
        put("compactIds", true)
    }

    /** Whether the machine leaves threads out; null while it has not said. */
    fun leavesOut(machine: Machine): Boolean? = machine.catalog.whole.takeIf { it.isNotEmpty() }?.flag("shellThreadFamilies")

    /** The worktrees that the agents of a thread worked in, the latest first. For one tap, not for a list. */
    suspend fun worktrees(backend: Backend, key: ThreadKey): List<String> {
        val machine = backend.machine(key.environmentId) ?: return emptyList()
        val found = HashMap<String, String>()
        machine.shell.data?.threads?.forEach { t ->
            val path = t.worktreePath
            if (path != null && t.lineage?.parentThreadId == key.threadId && t.lineage?.relationshipToParent == "subagent") found.merge(path, t.createdAt, ::maxOf)
        }
        if (leavesOut(machine) == true) (backend.calls(key.environmentId).ask(METHOD, question(key.threadId), MILLIS) as? Answer.Given)?.value.list("threads").forEach { t ->
            val path = t.text("worktreePath")
            val line = t.at("lineage")
            if (path != null && line.text("parentThreadId") == key.threadId && line.text("relationshipToParent") == "subagent") found.merge(path, t.text("createdAt").orEmpty(), ::maxOf)
        }
        return found.entries.sortedByDescending { it.value }.map { it.key }
    }
}

/**
 * The agents of a thread that are done and whose own thread was archived or deleted: they are listed no more. One the machine
 * leaves out is asked for, once for each new one, and stays until it is known to be gone. [changed] is told on the machine's thread.
 */
internal class GoneChildren(private val backend: Backend, private val key: ThreadKey, private val changed: () -> Unit) {
    /** The threads of the agents that are done. */
    @Volatile
    private var tracked: Set<String> = emptySet()

    @Volatile
    private var gone: Set<String> = emptySet()

    // Of the machine's thread.
    private var generation = 0L
    private var there: Set<String> = emptySet()
    private val asked = HashSet<String>()

    /** [all] without them; the same list when there are none. Any thread. */
    fun without(all: List<Subagent>): List<Subagent> {
        val g = gone
        return if (g.isEmpty() || all.none { isGone(it, g) }) all else all.filterNot { isGone(it, g) }
    }

    /** What [without] goes by: another object when it would answer otherwise. */
    val mark: Any get() = gone

    /** The thread's agents are others. Any thread. */
    fun of(all: List<Subagent>) {
        val now = all.mapNotNullTo(HashSet()) { s -> s.childThreadId?.takeUnless { isActive(s) } }
        if (now == tracked) return
        tracked = now
        backend.on(key.environmentId, {}, ::read)
    }

    /** The machine's list is another. On its thread. */
    fun read(machine: Machine) {
        val wanted = tracked
        val shell = machine.shell
        val threads = shell.data?.threads
        val now = if (wanted.isEmpty()) emptySet() else {
            // Only what the machine lists by now can prove that one is not there.
            if (threads == null || shell.status != ShellStatus.Live) return
            val leavesOut = ThreadFamilies.leavesOut(machine) ?: return
            if (shell.generation != generation) {
                generation = shell.generation
                there = emptySet()
                asked.clear()
            }
            val missing = HashSet(wanted)
            for (t in threads) if (t.id in missing && t.archivedAt == null && t.deletedAt == null) missing -= t.id
            if (leavesOut) {
                missing.removeAll { it in there && it !in shell.removedAt }
                if (missing.any { it !in asked && it !in shell.removedAt }) ask(machine, missing)
                missing.filterTo(HashSet()) { it in asked || it in shell.removedAt }
            } else missing
        }
        if (now == gone) return
        gone = now
        changed()
    }

    private var asking = false

    private fun ask(machine: Machine, missing: Set<String>) {
        if (asking) return
        val calls = machine.wires.calls ?: return
        val of = generation
        asking = true
        calls.call(ThreadFamilies.METHOD, ThreadFamilies.question(key.threadId).toString(), ThreadFamilies.MILLIS) { answer ->
            asking = false
            // One that failed is asked again when the list changes, not at once.
            if (answer !is Answer.Given || of != generation) return@call
            there = answer.value.list("threads").mapNotNullTo(HashSet()) { t -> t.text("id")?.takeIf { t.text("archivedAt") == null && t.text("deletedAt") == null } }
            asked += missing
            read(machine)
        }
    }

    private fun isGone(s: Subagent, gone: Set<String>) = s.childThreadId.let { it != null && it in gone } && !isActive(s)

    private fun isActive(s: Subagent) = s.status == ItemStatus.Pending || s.status == ItemStatus.Running || s.status == ItemStatus.Waiting
}
