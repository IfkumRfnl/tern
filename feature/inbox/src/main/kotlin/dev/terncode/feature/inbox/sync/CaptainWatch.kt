// Ported from T3 Code packages/client-runtime/src/state/threadShell.ts (childrenByParentKeyAtom, captainThreadInputsAtom,
// captainWorkersAtom, isAnsweringChildQuestion) and state/captain.ts (captainRequestThreadsAtom, captainCounts, captainWork,
// withCaptainRequests, captainRowLine) at b8e36dc67 (MIT, see NOTICE).
package dev.terncode.feature.inbox.sync

import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.protocol.model.CaptainCounts
import dev.terncode.protocol.model.Captains
import dev.terncode.protocol.model.ShellThread
import dev.terncode.sync.ServerClock

/** A thread and the machine it is on. The thread is the shell's object: another one means that it changed. */
data class ThreadAt(val environmentId: String, val thread: ShellThread) {
    val key: ThreadKey get() = ThreadKey(environmentId, thread.id)
}

/** What a captain's row says of its threads. [since]: when those at work began, 0 when that is not known, null: none works. */
data class CaptainWork(val counts: CaptainCounts, val asks: ChildAsks, val since: Long?)

/** [asking]: the threads below it, on any machine, that need the user now, in the order they came to. */
data class CaptainState(val captain: ThreadAt, val asking: List<ThreadAt>, val work: CaptainWork)

/** Every captain there is, and by each thread that one runs, directly or through others, the captain nearest above it. */
data class CaptainFleet(val captains: Map<ThreadKey, CaptainState> = emptyMap(), val above: Map<ThreadKey, ThreadKey> = emptyMap()) {
    fun above(key: ThreadKey): ThreadAt? = above[key]?.let { captains[it]?.captain }
}

/** A machine as [CaptainWatch] reads it. */
class CaptainMachine(val environmentId: String, val isConnected: Boolean, val threads: Collection<ShellThread>)

/**
 * What the threads of every captain need from the user, for the list, the chat and the page of its threads alike. The captain
 * gets the first go at a question of its threads; a thread that has reached the user stays with them until it needs nothing.
 * One thread at a time.
 */
class CaptainWatch(private val now: () -> Long) {
    private var before = CaptainFleet()

    /** When a captain's own time to answer is over; 0 for none. */
    var wakeAt = 0L
        private set

    /** The same object while nothing in it changes. */
    fun update(machines: List<CaptainMachine>): CaptainFleet {
        wakeAt = 0
        val captains = machines.flatMap { m -> m.threads.filter { it.captain != null && it.archivedAt == null && it.deletedAt == null }.map { ThreadAt(m.environmentId, it) } }
        if (captains.isEmpty()) {
            if (before.captains.isNotEmpty()) before = CaptainFleet()
            return before
        }
        val tree = Tree(machines)
        val next = captains.associate { c ->
            val asking = asking(c, tree, before.captains[c.key]?.asking.orEmpty())
            c.key to CaptainState(c, asking, work(c, tree, asking))
        }
        val fleet = CaptainFleet(next, tree.threads.mapNotNull { (key, _) -> above(key, tree, next.keys)?.let { key to it } }.toMap())
        if (fleet != before) before = fleet
        return before
    }

    /** T3 `createRunningCaptainAtom`. */
    private fun above(key: ThreadKey, tree: Tree, captains: Set<ThreadKey>): ThreadKey? {
        val seen = HashSet<ThreadKey>()
        var at = key
        while (seen.add(at)) {
            val t = tree.threads[at] ?: return null
            if (t.lineage?.sideChat == true) return null
            val parent = Captains.parentOf(at.environmentId, t)?.let { (environment, id) -> ThreadKey(environment, id) } ?: return null
            if (parent in captains) return parent
            // The top of the tree still answers when a thread between it and this one is gone.
            t.lineage?.rootThreadId?.let { ThreadKey(at.environmentId, it) }?.takeIf { it in captains && it != key }?.let { return it }
            at = parent
        }
        return null
    }

    private class Tree(machines: List<CaptainMachine>) {
        val threads = HashMap<ThreadKey, ShellThread>()
        val children = HashMap<ThreadKey, ArrayList<ThreadAt>>()
        private val connected = machines.filter { it.isConnected }.mapTo(HashSet()) { it.environmentId }

        init {
            for (m in machines) for (t in m.threads) {
                val at = ThreadAt(m.environmentId, t)
                threads[at.key] = t
                Captains.parentOf(m.environmentId, t)?.let { (environment, id) -> children.getOrPut(ThreadKey(environment, id)) { ArrayList(4) } += at }
            }
        }

        fun isConnected(t: ThreadAt) = t.environmentId in connected
    }

    private fun asking(captain: ThreadAt, tree: Tree, known: List<ThreadAt>): List<ThreadAt> {
        val seen = hashSetOf(captain.key)
        val open = ArrayDeque(listOf(captain.key))
        val asking = ArrayList<ThreadAt>()
        while (open.isNotEmpty()) for (child in tree.children[open.removeFirst()].orEmpty()) {
            if (!seen.add(child.key)) continue
            open += child.key
            if (asks(child.thread) && (known.any { it.key == child.key } || isDue(child, tree))) asking += child
        }
        // One that joins goes last, so the card the user looks at stays in front.
        val kept = known.mapNotNull { old -> asking.firstOrNull { it.key == old.key } }
        return kept + asking.filter { it !in kept }
    }

    /** Whether the user is asked now, or the thread above may still answer it. */
    private fun isDue(t: ThreadAt, tree: Tree): Boolean {
        val request = t.thread.pendingRuntimeRequest?.takeIf { it.kind == USER_INPUT && !it.userOnly } ?: return true
        val parent = Captains.parentOf(t.environmentId, t.thread)?.let { (environment, id) -> tree.threads[ThreadKey(environment, id)] } ?: return true
        val asked = ShellRows.millis(request.createdAt)
        val at = ServerClock.toPhone(t.environmentId, asked) + ANSWER_MILLIS
        if (at <= now() || !isAnswering(parent, asked)) return true
        if (wakeAt == 0L || at < wakeAt) wakeAt = at
        return false
    }

    private fun work(captain: ThreadAt, tree: Tree, asking: List<ThreadAt>): CaptainWork {
        val waiting = asking.mapTo(HashSet()) { it.key }
        val workers = tree.children[captain.key].orEmpty().filter { it.key !in waiting && it.thread.lineage?.sideChat != true && it.thread.archivedAt == null && RowStatuses.delegatedIsWorking(it.thread) && tree.isConnected(it) }
        val asks = if (asking.isEmpty()) ChildAsks.Nothing else if (asking.any { ShellRows.asksApproval(it.thread) }) ChildAsks.Approval else ChildAsks.Question
        return CaptainWork(Captains.counts(captain.thread, asking.map { it.thread }), asks, RowStatuses.captainSince(captain.thread, workers.map { it.thread }))
    }

    companion object {
        private const val USER_INPUT = "user_input"

        /** T3 `CAPTAIN_ANSWER_MS`. */
        private const val ANSWER_MILLIS = 30_000L

        /** A captain's user sees no thread of it, so a question that outlived its run counts as well. */
        fun asks(t: ShellThread): Boolean = t.archivedAt == null && t.deletedAt == null && t.creationSource != "provider" && (Captains.asksUser(t) || BackgroundTasks.needsUser(t.pendingBackgroundTasks))

        /** T3 `isAnsweringChildQuestion`: it is in a turn, or about to be woken for what was asked at [asked]. */
        private fun isAnswering(parent: ShellThread, asked: Long): Boolean {
            if (RowStatuses.isLive(parent)) return true
            if (ShellRows.millis(parent.latestRunRequestedAt) >= asked) return false
            val ended = parent.captain != null || ShellRows.wasStopped(parent)
            return !(ended && ShellRows.millis(parent.latestRunCompletedAt) >= asked)
        }
    }
}
