// Ported from T3 Code at 2fe9f932 (MIT, see NOTICE): packages/client-runtime/src/state/threadActivityAnnouncement.ts
// (nextThreadAnnouncement, runOutcomeText, announcedRun), apps/mobile/src/features/threads/threadStatusAnnouncement.ts
// (nextThreadActivitySnapshot) and the activity run of packages/client-runtime/src/state/threadExecution.ts
// (deriveThreadActivityRun), packages/shared/src/orchestrationV2ThreadError.ts (latestExecutedRun, runRanAfter).

package dev.terncode.live

import dev.terncode.protocol.model.RequestStatus
import dev.terncode.protocol.model.Run
import dev.terncode.protocol.model.RunStatus
import dev.terncode.protocol.model.RuntimeRequest
import java.time.Instant

/** What the open thread is doing, as a screen reader follows it. [status]: working, approval, input or idle; run statuses as on the wire. */
internal data class ActivitySnapshot(val status: String, val requestId: String?, val runId: String?, val runStatus: String?)

/** [turnRunId]: the turn under way, [UNKNOWN] until its run shows up, null between turns. */
internal data class AnnouncementMemory(val snapshot: ActivitySnapshot, val turnRunId: String?, val settledRunId: String?, val idleRunId: String?)

/** What the thread screen shows: its cards, the shell's request, whether it works, and the run it reports. */
internal data class ActivityInput(
    val approvalRequestId: String?,
    val userInputRequestId: String?,
    val shellRequestId: String?,
    val shellPendingUserInput: Boolean,
    val working: Boolean,
    val run: Pair<String, String>?,
)

/** [cardRequestIds]: requests the thread screen has shown as a card. */
internal data class ActivityMemory(val snapshot: ActivitySnapshot, val cardRequestIds: Set<String>)

internal object ThreadSpeech {
    const val UNKNOWN = "unknown"
    const val WORKING = "Working"
    const val APPROVAL = "Needs approval"
    const val INPUT = "Needs your input"

    private val ACTIVE = setOf("preparing", "starting", "running", "waiting")
    private val STARTING = setOf("queued", "preparing", "starting")

    fun outcome(status: String?): String? = when (status) {
        "completed" -> "Done"
        "failed" -> "Failed"
        "interrupted", "cancelled" -> "Stopped"
        else -> null
    }

    /** What a screen reader hears when the open thread's turn changes. The first snapshot is a silent baseline. */
    fun next(previous: AnnouncementMemory?, next: ActivitySnapshot): Pair<AnnouncementMemory, String?> {
        val idle = next.status == "idle"
        val idleRunId = if (idle && next.runStatus !in STARTING) next.runId else previous?.idleRunId
        val newRunId = if (!idle && next.runStatus in ACTIVE && next.runId != idleRunId) next.runId else null
        if (previous == null) {
            val turn = if (idle) null else (newRunId ?: UNKNOWN)
            return AnnouncementMemory(next, turn, if (outcome(next.runStatus) == null) null else next.runId, idleRunId) to null
        }
        val memory = previous.copy(snapshot = next, idleRunId = idleRunId)
        val turnRunId = previous.turnRunId
        if (!idle) return busy(previous, memory, next, newRunId)
        val outcome = outcome(next.runStatus)
        return when {
            turnRunId == null -> memory.copy(settledRunId = if (outcome == null) previous.settledRunId else next.runId) to null
            next.runStatus == "rolled_back" -> memory.copy(turnRunId = null, settledRunId = next.runId) to null
            outcome == null -> memory to null
            next.runId == previous.settledRunId -> memory.copy(turnRunId = null) to null
            turnRunId == UNKNOWN && next.runId == previous.idleRunId -> memory.copy(settledRunId = next.runId) to null
            else -> memory.copy(turnRunId = null, settledRunId = next.runId) to outcome
        }
    }

    private fun busy(previous: AnnouncementMemory, memory: AnnouncementMemory, next: ActivitySnapshot, newRunId: String?): Pair<AnnouncementMemory, String?> {
        val turnRunId = previous.turnRunId
        val started = turnRunId == null || (newRunId != null && turnRunId != UNKNOWN && newRunId != turnRunId)
        val nextTurn = if (started || turnRunId == UNKNOWN) (newRunId ?: UNKNOWN) else turnRunId
        val same = previous.snapshot.status == next.status && previous.snapshot.requestId == next.requestId
        val words = when {
            next.status == "approval" -> APPROVAL.takeUnless { same }
            next.status == "input" -> INPUT.takeUnless { same }
            started -> WORKING
            else -> null
        }
        return memory.copy(turnRunId = nextTurn) to words
    }

    /** T3 `nextThreadActivitySnapshot`: a shell request a card already showed is the one answered, so it is not new. */
    fun activity(previous: ActivityMemory?, input: ActivityInput): ActivityMemory {
        val card = input.approvalRequestId ?: input.userInputRequestId
        val seen = previous?.cardRequestIds.orEmpty()
        val shell = input.shellRequestId
        val requestId = card ?: if (shell != null && shell in seen) previous?.snapshot?.requestId else shell
        val status = when {
            input.approvalRequestId != null -> "approval"
            input.userInputRequestId != null || input.shellPendingUserInput -> "input"
            input.working -> "working"
            else -> "idle"
        }
        return ActivityMemory(ActivitySnapshot(status, requestId, input.run?.first, input.run?.second), if (card == null || card in seen) seen else seen + card)
    }

    /** What the thread's records show. [shellRequest]: the shell's waiting request and whether it is a question. */
    fun input(runs: List<Run>, requests: List<RuntimeRequest>, shellRequest: Pair<String, Boolean>?): ActivityInput {
        val waiting = requests.filter { it.status == RequestStatus.Pending && it.kind !in NO_CARD }
        val activity = runs.filter { it.status.wire in ACTIVE }.maxByOrNull { it.ordinal } ?: runs.filterNot { it.queueHeld && it.status == RunStatus.Queued }.maxByOrNull { it.ordinal }
        val run = announced(activity, runs)
        return ActivityInput(
            approvalRequestId = waiting.firstOrNull { it.kind != USER_INPUT }?.id,
            userInputRequestId = waiting.firstOrNull { it.kind == USER_INPUT }?.id,
            shellRequestId = shellRequest?.first,
            shellPendingUserInput = shellRequest?.second == true,
            working = activity != null && activity.status.wire in ACTIVE,
            run = run?.let { it.id to it.status.wire },
        )
    }

    /** T3 `announcedRun`: a queued message cancelled before it started never ran; the turn ended as the last run that did. */
    private fun announced(activity: Run?, runs: List<Run>): Run? =
        if (activity?.status != RunStatus.Cancelled || activity.startedAt != null) activity else latestExecuted(runs)

    private fun latestExecuted(runs: List<Run>): Run? {
        var latest: Run? = null
        for (run in runs) {
            if (run.status == RunStatus.Queued || run.status == RunStatus.Cancelled && run.startedAt == null) continue
            if (latest == null || ranAfter(run, latest)) latest = run
        }
        return latest
    }

    private fun ranAfter(run: Run, other: Run): Boolean {
        fun end(r: Run) = r.completedAt?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: Long.MAX_VALUE
        return if (end(run) == end(other)) run.ordinal > other.ordinal else end(run) > end(other)
    }

    private val NO_CARD = setOf("auth_refresh", "dynamic_tool_call")
    private const val USER_INPUT = "user_input"
}

/** Follows one open thread; says nothing for the first look at it, nor while it is not in front. Any one thread at a time. */
internal class ThreadSpeaker {
    private var activity: ActivityMemory? = null
    private var memory: AnnouncementMemory? = null

    /** What to say now, if anything. */
    fun heard(input: ActivityInput): String? {
        val next = ThreadSpeech.activity(activity, input)
        activity = next
        val (m, words) = ThreadSpeech.next(memory, next.snapshot)
        memory = m
        return words
    }

    /** The thread left the screen: its next look is a baseline again. */
    fun forget() {
        activity = null
        memory = null
    }
}
