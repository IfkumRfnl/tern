package dev.terncode.protocol.model

import kotlinx.serialization.Required
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

/** One inbox row. Shell responses never use the id table, so ids are plain strings. */
@Serializable
class ShellThread : Entity {
    @Required override var id: String = ""; internal set
    @Required var projectId: String = ""; internal set
    var title: String = ""; internal set
    var providerInstanceId: String = ""; internal set
    var modelSelection: ModelSelection = ModelSelection(); internal set
    var runtimeMode: RuntimeMode = RuntimeMode.Unknown; internal set
    var interactionMode: String = ""; internal set
    var branch: String? = null; internal set
    var worktreePath: String? = null; internal set
    var linkedPullRequest: RawJson? = null; internal set
    var pullRequests: RawJson? = null; internal set
    var branchPullRequest: RawJson? = null; internal set
    var issues: RawJson? = null; internal set
    var lineage: Lineage? = null; internal set
    var forkedFrom: RawJson? = null; internal set
    var activeProviderThreadId: String? = null; internal set
    var linkOrigin: RawJson? = null; internal set

    /** Where it stands in a move to another machine. */
    var handoff: RawJson? = null; internal set

    /** Something keeps it from moving to another machine now, such as a message that waits there. */
    var handoffBlocked: Boolean = false; internal set

    /** The thread on another machine that this one goes on from, if it was moved here. */
    var movedFrom: RawJson? = null; internal set
    var delegatedFrom: RawJson? = null; internal set
    var workflowRun: RawJson? = null; internal set
    var creationSource: String = ""; internal set
    var latestRunId: String? = null; internal set
    var latestRunRequestedAt: String? = null; internal set
    var latestRunStartedAt: String? = null; internal set
    var latestRunCompletedAt: String? = null; internal set

    /** [latestRunCompletedAt] was in the row, null or not: older servers leave it out (T3 `presentThreadShell`). */
    @Transient
    var latestRunCompletedSent: Boolean = false; internal set
    var latestRunStopRequested: Boolean = false; internal set
    var latestRunBackgroundWake: Boolean = false; internal set

    /** The last run was a scheduled check that had nothing to say: no result to mark Done. */
    var latestRunQuiet: Boolean = false; internal set
    var activeRunId: String? = null; internal set
    var activityRunStartedAt: String? = null; internal set
    var activityRunStatus: String? = null; internal set

    /** [activityRunStatus] was in the row, null or not: older servers leave it out (T3 `isChildRunLive`). */
    @Transient
    var activityRunSent: Boolean = false; internal set
    var blockedOnThreadWait: Boolean = false; internal set
    var status: RunStatus = RunStatus.Unknown; internal set
    var lastError: String? = null; internal set
    var lastErrorClass: String? = null; internal set
    var lastErrorCode: String? = null; internal set
    var usageLimitResetAt: String? = null; internal set
    var pendingRuntimeRequest: PendingRequest? = null; internal set
    var pendingGuestMessageCount: Int? = null; internal set
    var latestUserMessageAt: String? = null; internal set
    var latestUserAuthoredMessageAt: String? = null; internal set
    var hasActionableProposedPlan: Boolean = false; internal set
    var pendingBackgroundTasks: RawJson? = null; internal set
    var runningSubagentCount: Int? = null; internal set
    var providerInstanceHistory: List<String> = emptyList(); internal set
    var goal: RawJson? = null; internal set
    var itemCount: Int = 0; internal set
    var visibleItemCount: Int = 0; internal set
    var createdAt: String = ""; internal set
    var updatedAt: String = ""; internal set
    var archivedAt: String? = null; internal set
    var settledOverride: String? = null; internal set
    var settledAt: String? = null; internal set
    var unsettledAt: String? = null; internal set
    var snoozedUntil: String? = null; internal set
    var snoozedAt: String? = null; internal set
    var limitRecovery: RawJson? = null; internal set
    var pinnedAt: String? = null; internal set
    var autoSettleDisabledAt: String? = null; internal set
    var pinOrderKey: String? = null; internal set
    var activeOrderKey: String? = null; internal set
    var tags: List<String> = emptyList(); internal set

    /** T3's Thread groups beta: the group it is in, joined across machines by id. Absent on servers without it. */
    var group: ThreadGroup? = null; internal set

    /** Set while the thread is a captain (T3 Captains): it runs other threads and speaks for them. */
    var captain: Captain? = null; internal set
    var lastVisitedAt: String? = null; internal set
    var opens: RawJson? = null; internal set
    var titleRegeneration: RawJson? = null; internal set
    var deletedAt: String? = null; internal set

    /** The row's JSON, hashed while it was read: equal rows keep their object. 0 when it is not known. */
    @Transient
    var contentHash: Long = 0; internal set

    fun sameContent(other: ShellThread): Boolean = contentHash != 0L && contentHash == other.contentHash && id == other.id

    /** T3 `ThreadGroup` (orchestrationV2.ts at f4d575a3e); [icon] is its `ProjectIconOverride` (704a041d1). */
    @Serializable
    data class ThreadGroup(val id: String, val name: String, val icon: RawJson? = null)

    @Serializable
    data class PendingRequest(val id: String, val kind: String = "", val createdAt: String = "", val blocking: Boolean? = null, val userOnly: Boolean = false)
}

@Serializable
class ShellProject : Entity, Cloneable {
    @Required override var id: String = ""; internal set
    var title: String = ""; internal set
    var hasCustomTitle: Boolean = false; internal set
    var workspaceRoot: String = ""; internal set
    var repositoryIdentity: RawJson? = null; internal set
    var defaultModelSelection: ModelSelection? = null; internal set
    var defaultThreadEnvMode: String? = null; internal set
    var faviconPath: String? = null; internal set
    var projectIcon: RawJson? = null; internal set
    var scripts: RawJson? = null; internal set
    var trackedFolders: RawJson? = null; internal set
    var pinnedAt: String? = null; internal set
    var archivedAt: String? = null; internal set
    var createdAt: String = ""; internal set
    var updatedAt: String = ""; internal set

    /** As in [ShellThread], of the record as it came: [withIdentity] changes it too. */
    @Transient
    var contentHash: Long = 0; internal set

    fun sameContent(other: ShellProject): Boolean = contentHash != 0L && contentHash == other.contentHash && id == other.id && repositoryIdentity == other.repositoryIdentity

    fun withIdentity(identity: RawJson?): ShellProject = (clone() as ShellProject).also { it.repositoryIdentity = identity }
}

@Serializable
class ShellSnapshot(val snapshotSequence: Long) {
    var threads: List<ShellThread> = emptyList(); internal set

    /** Not kept by the decoder of the app: the archive has its own query. */
    var archivedThreads: List<ShellThread> = emptyList(); internal set
    var projects: List<ShellProject> = emptyList(); internal set
    var olderSettled: RawJson? = null; internal set

    /** Names the repository identities an HTTP snapshot carried; the socket has no such member. */
    @Transient
    var projectIdentities: String? = null; internal set

    companion object {
        fun of(sequence: Long, threads: List<ShellThread>, projects: List<ShellProject>, olderSettled: RawJson?): ShellSnapshot = ShellSnapshot(sequence).also {
            it.threads = threads
            it.projects = projects
            it.olderSettled = olderSettled
        }
    }
}

/** `kind` is the first key of every item on the wire, so the generated decoder never builds a tree. */
@Serializable
sealed class ShellStreamItem

/**
 * With [resolvedRepositoryIdentityRoots] the snapshot only enriches projects: its `threads` list is empty and
 * must not replace anything. Without it the snapshot replaces the whole shell.
 */
@Serializable @SerialName("snapshot")
class ShellSnapshotItem(val snapshot: ShellSnapshot, val resolvedRepositoryIdentityRoots: List<String>? = null) : ShellStreamItem() {
    val isEnrichment: Boolean get() = resolvedRepositoryIdentityRoots != null
}

/** [throughSequence]: after a resume, the sequence the server's replay is verified through, events it filtered out included (T3 #49735). */
@Serializable @SerialName("synchronized")
data class ShellSynchronized(val throughSequence: Long? = null) : ShellStreamItem()

@Serializable @SerialName("snapshot-required")
data object ShellSnapshotRequired : ShellStreamItem()

@Serializable @SerialName("project.updated")
class ShellProjectUpdated(val sequence: Long, val project: ShellProject) : ShellStreamItem()

@Serializable @SerialName("project.removed")
class ShellProjectRemoved(val sequence: Long, val projectId: String) : ShellStreamItem()

@Serializable @SerialName("thread.updated")
class ShellThreadUpdated(val sequence: Long, val location: String, val thread: ShellThread) : ShellStreamItem()

@Serializable @SerialName("thread.removed")
class ShellThreadRemoved(val sequence: Long, val location: String, val threadId: String) : ShellStreamItem()

/** A kind this client does not know. */
@Serializable
class ShellUnknown(val sequence: Long? = null) : ShellStreamItem()
