// Ported from T3 Code packages/client-runtime/src/state/captainMoves.ts (sendCaptainMoves, captainLinkOffer) and
// state/captain.ts (captainsFor, groupThreadsForNewCaptain, captainGroupOffer) at b8e36dc67 (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.calls.Answer
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.flag
import dev.terncode.calls.text
import dev.terncode.feature.inbox.model.Bucket
import dev.terncode.feature.inbox.model.InboxState
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.inbox.sync.CaptainFleet
import dev.terncode.feature.inbox.sync.ShellRows
import dev.terncode.feature.inbox.sync.ThreadAt
import dev.terncode.protocol.model.ShellThread
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** To [captain], or back from it. Either can be on another machine than the thread. */
internal data class CaptainMove(val captain: ThreadKey, val takes: Boolean) {
    val back: CaptainMove get() = copy(takes = !takes)
}

/** How one thread's move went. [Declined]: the user did not want the link, so there is nothing to report. */
internal sealed interface Moved {
    data object Done : Moved
    data object Declined : Moved
    data class Refused(val words: String) : Moved
}

/** What [CaptainMoves.send] needs of the machines and of the user. */
internal interface CaptainPaths {
    /** `thread.captain.assign` on the thread's own machine; null when it took it. */
    suspend fun assign(thread: ThreadKey, move: CaptainMove): String?

    /** Asks the captain's machine to move a thread on another one. */
    suspend fun moveLinked(thread: ThreadKey, move: CaptainMove): Linked

    /** Asks the user for the link that the captain's machine lacks; whether to try again. */
    suspend fun offerLink(captainOn: String, threadOn: String): Boolean
}

/** [settled]: the thread's own machine knows of it too. [needsLink]: linking the machines, again or with full access, is all it lacks. */
internal data class Linked(val settled: Boolean, val trouble: String? = null, val needsLink: Boolean = false)

internal object CaptainMoves {
    /** Each thread's move, in the order given. Threads that only lack a link wait for one question to the user, then go again. */
    suspend fun send(threads: List<ThreadKey>, move: CaptainMove, paths: CaptainPaths): List<Moved> = coroutineScope {
        val first = threads.map { async { one(it, move, paths) } }.awaitAll()
        val results = first.mapTo(ArrayList()) { it.first }
        val lacking = threads.indices.filter { first[it].second }.groupBy { threads[it].environmentId }
        for ((environment, blocked) in lacking) {
            val again = paths.offerLink(move.captain.environmentId, environment)
            blocked.map { i -> async { results[i] = if (again) one(threads[i], move, paths).first else Moved.Declined } }.awaitAll()
        }
        results
    }

    /** With whether it lacks a link. */
    private suspend fun one(thread: ThreadKey, move: CaptainMove, paths: CaptainPaths): Pair<Moved, Boolean> {
        if (thread.environmentId == move.captain.environmentId) return of(paths.assign(thread, move)) to false
        val linked = paths.moveLinked(thread, move)
        if (move.takes) return of(linked.trouble) to linked.needsLink
        if (linked.trouble == null && linked.settled) return Moved.Done to false
        // The captain's machine is off, or cannot reach the thread's. This phone may reach it.
        return of(paths.assign(thread, move)) to false
    }

    private fun of(trouble: String?): Moved = if (trouble == null) Moved.Done else Moved.Refused(trouble)

    /** `captains.moveLinkedThread` on the captain's machine. */
    suspend fun ask(calls: MachineCalls, thread: ThreadKey, move: CaptainMove): Linked {
        val payload = buildJsonObject {
            put("captainThreadId", move.captain.threadId)
            put("environmentId", thread.environmentId)
            put("threadId", thread.threadId)
            put("move", if (move.takes) "take" else "give_back")
        }
        return when (val a = calls.ask("captains.moveLinkedThread", payload, LINKED_MILLIS)) {
            is Answer.Given -> Linked(a.value.flag("settled"))
            is Answer.Refused -> Linked(false, a.words, a.tag == "CaptainLinkedThreadError" && a.error.text("reason") in LINK_REASONS)
            Answer.None -> Linked(false, "${calls.name} did not answer. Check the connection and try again.")
        }
    }

    /** Whether a captain can take this thread over. The machine checks the same rules. */
    private fun canMove(t: ShellThread) =
        t.captain == null && ShellRows.isListed(t) && t.delegatedFrom == null && t.workflowRun == null && t.handoff == null

    /** Always on its own machine, and elsewhere when both can hand a thread over ([claims]). */
    private fun reaches(captainOn: String, threadOn: String, claims: Set<String>) = captainOn == threadOn || captainOn in claims && threadOn in claims

    /** The captains that can take [t] over, the newest first. */
    fun takers(t: ThreadAt, fleet: CaptainFleet, claims: Set<String>): List<ThreadAt> = if (!canMove(t.thread)) emptyList() else fleet.captains.values.map { it.captain }
        .filter { it.thread.settledOverride != "settled" && reaches(it.environmentId, t.environmentId, claims) }.sortedByDescending { it.thread.createdAt }

    /** The other threads under the heading of [captain]'s group that it can take over. Settled threads are history, and a settled captain is offered none. */
    fun group(captain: ThreadKey, state: InboxState, claims: Set<String>, shell: (ThreadKey) -> ShellThread?): List<ThreadKey> {
        val rows = state.sections.flatMap { it.rows }
        val own = rows.firstOrNull { it.key == captain } ?: return emptyList()
        val group = own.marks.group ?: return emptyList()
        if (own.bucket == Bucket.Settled) return emptyList()
        return rows.filter {
            it.key != captain && it.marks.group?.id == group.id && it.bucket != Bucket.Settled && (it.bucket == Bucket.Snoozed) == (own.bucket == Bucket.Snoozed) &&
                reaches(captain.environmentId, it.key.environmentId, claims) && shell(it.key)?.let(::canMove) == true
        }.map { it.key }
    }

    fun groupWords(group: String, others: Int): String =
        "This thread becomes a captain. " + if (others == 1) "The other thread in \"$group\" can move to it." else "The other $others threads in \"$group\" can move to it."

    fun linkWords(from: String, to: String): String =
        "This captain runs on $from and the thread is on $to. To run threads there, $from needs a link with full access: every agent on $from can then work on $to as you. You can revoke it in Settings on $to."

    private val LINK_REASONS = setOf("link_missing", "link_expired", "link_access")
    private const val LINKED_MILLIS = 30_000L
}
