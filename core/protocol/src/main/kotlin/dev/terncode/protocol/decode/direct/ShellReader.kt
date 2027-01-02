package dev.terncode.protocol.decode.direct

import dev.terncode.protocol.model.RawJson
import dev.terncode.protocol.model.RunStatus
import dev.terncode.protocol.model.RuntimeMode
import dev.terncode.protocol.model.ShellProject
import dev.terncode.protocol.model.ShellProjectRemoved
import dev.terncode.protocol.model.ShellProjectUpdated
import dev.terncode.protocol.model.ShellSnapshot
import dev.terncode.protocol.model.ShellSnapshotItem
import dev.terncode.protocol.model.ShellSnapshotRequired
import dev.terncode.protocol.model.ShellStreamItem
import dev.terncode.protocol.model.ShellSynchronized
import dev.terncode.protocol.model.ShellThread
import dev.terncode.protocol.model.ShellThreadRemoved
import dev.terncode.protocol.model.ShellThreadUpdated
import dev.terncode.protocol.model.ShellUnknown

/**
 * Reads the shell: one row per thread, the projects, and the stream values around them. A row that cannot be read is left
 * out, and an update of one is a value of an unknown kind: the other rows go on, and a replay of the same value would fail
 * the same way for ever.
 */
internal object ShellReader {
    fun item(r: JsonReader): ShellStreamItem {
        val kind = r.stringAhead(Keys.KIND) ?: r.fail("a value without a kind")
        val value = Value()
        r.members { value.member(it, r) }
        r.end()
        return value.item(kind, r)
    }

    /** The members of all kinds together: which must be there depends on the kind. */
    private class Value {
        private var sequence = -1L
        private var snapshot: ShellSnapshot? = null
        private var roots: List<String>? = null
        private var project: ShellProject? = null
        private var thread: ShellThread? = null
        private var projectId: String? = null
        private var threadId: String? = null
        private var location = ""
        private var isUnreadable = false
        private var through = -1L

        fun member(key: Int, r: JsonReader) {
            when (key) {
                Keys.SEQUENCE -> sequence = r.sequenceOrMinusOne()
                Keys.SNAPSHOT -> snapshot = snapshot(r)
                Keys.RESOLVED_REPOSITORY_IDENTITY_ROOTS -> roots = if (r.isNull()) null else r.list { r.string() }
                Keys.PROJECT -> project = r.readable { project(r) }.also { isUnreadable = it == null }
                Keys.THREAD -> thread = r.readable { thread(r) }.also { isUnreadable = it == null }
                Keys.PROJECT_ID -> projectId = r.stringOrNull()
                Keys.THREAD_ID -> threadId = r.stringOrNull()
                Keys.LOCATION -> location = r.text()
                Keys.THROUGH_SEQUENCE -> through = r.sequenceOrMinusOne()
                else -> r.skip()
            }
        }

        fun item(kind: String, r: JsonReader): ShellStreamItem = when (kind) {
            "snapshot" -> ShellSnapshotItem(snapshot ?: r.fail("a snapshot without content"), roots)
            "synchronized" -> ShellSynchronized(through.takeIf { it >= 0 })
            "snapshot-required" -> ShellSnapshotRequired
            "project.updated" -> if (isUnreadable) ShellUnknown(counted(r)) else ShellProjectUpdated(counted(r), project ?: r.fail("no project"))
            "project.removed" -> ShellProjectRemoved(counted(r), projectId ?: r.fail("no project id"))
            "thread.updated" -> if (isUnreadable) ShellUnknown(counted(r)) else ShellThreadUpdated(counted(r), location, thread ?: r.fail("no thread"))
            "thread.removed" -> ShellThreadRemoved(counted(r), location, threadId ?: r.fail("no thread id"))
            else -> ShellUnknown(sequence.takeIf { it >= 0 })
        }

        private fun counted(r: JsonReader): Long = if (sequence >= 0) sequence else r.fail("no sequence")
    }

    fun snapshot(r: JsonReader): ShellSnapshot {
        var sequence = -1L
        val out = ShellSnapshot(0)
        r.members {
            when (it) {
                Keys.SNAPSHOT_SEQUENCE -> sequence = r.sequence()
                Keys.THREADS -> out.threads = r.readableList { thread(r) }
                Keys.PROJECTS -> out.projects = r.readableList { project(r) }
                Keys.OLDER_SETTLED -> out.olderSettled = r.rawOrNull()
                Keys.PROJECT_IDENTITIES -> out.projectIdentities = r.stringOrNull()
                else -> r.skip()
            }
        }
        if (sequence < 0) r.fail("a snapshot without its sequence")
        return ShellSnapshot(sequence).also {
            it.threads = out.threads
            it.projects = out.projects
            it.olderSettled = out.olderSettled
            it.projectIdentities = out.projectIdentities
        }
    }

    /** A page of `orchestration.getOlderSettledThreads`. */
    fun page(r: JsonReader): List<ShellThread> {
        var threads: List<ShellThread> = emptyList()
        r.members { if (it == Keys.THREADS) threads = r.readableList { thread(r) } else r.skip() }
        r.end()
        return threads
    }

    fun thread(r: JsonReader): ShellThread {
        val row = ShellThread()
        r.peek()
        val start = r.at
        r.members { if (!row.identity(it, r) && !row.links(it, r) && !row.activity(it, r) && !row.moments(it, r)) r.skip() }
        if (row.id.isEmpty()) r.fail("a thread without an id")
        row.contentHash = contentHash(r.s, start, r.at)
        return row
    }

    private fun ShellThread.identity(key: Int, r: JsonReader): Boolean {
        when (key) {
            Keys.ID -> id = r.string()
            Keys.PROJECT_ID -> projectId = r.text()
            Keys.TITLE -> title = r.text()
            Keys.PROVIDER_INSTANCE_ID -> providerInstanceId = r.text()
            Keys.MODEL_SELECTION -> modelSelection = PartReader.modelSelection(r)
            Keys.RUNTIME_MODE -> runtimeMode = r.enum(RuntimeMode.Codec)
            Keys.INTERACTION_MODE -> interactionMode = r.text()
            Keys.BRANCH -> branch = r.stringOrNull()
            Keys.WORKTREE_PATH -> worktreePath = r.stringOrNull()
            Keys.LINEAGE -> lineage = PartReader.lineage(r)
            Keys.CREATION_SOURCE -> creationSource = r.text()
            Keys.STATUS -> status = r.enum(RunStatus.Codec)
            Keys.TAGS -> tags = r.list { r.string() }
            Keys.GROUP -> group = group(r)
            Keys.CAPTAIN -> captain = captain(r)
            else -> return false
        }
        return true
    }

    /** T3 `ThreadGroup`: null for none, and for one without its id or name (it would have no heading). */
    private fun group(r: JsonReader): ShellThread.ThreadGroup? {
        if (r.peek() != '{') {
            r.skip()
            return null
        }
        var id = ""
        var name = ""
        var icon: RawJson? = null
        r.members {
            when (it) {
                Keys.ID -> id = r.text()
                Keys.NAME -> name = r.text()
                Keys.ICON -> icon = r.rawOrNull()
                else -> r.skip()
            }
        }
        return if (id.isBlank() || name.isBlank()) null else ShellThread.ThreadGroup(id, name.trim(), icon)
    }

    private fun ShellThread.links(key: Int, r: JsonReader): Boolean {
        when (key) {
            Keys.LINKED_PULL_REQUEST -> linkedPullRequest = r.rawOrNull()
            Keys.PULL_REQUESTS -> pullRequests = r.rawOrNull()
            Keys.BRANCH_PULL_REQUEST -> branchPullRequest = r.rawOrNull()
            Keys.ISSUES -> issues = r.rawOrNull()
            Keys.FORKED_FROM -> forkedFrom = r.rawOrNull()
            Keys.ACTIVE_PROVIDER_THREAD_ID -> activeProviderThreadId = r.stringOrNull()
            Keys.LINK_ORIGIN -> linkOrigin = r.rawOrNull()
            Keys.HANDOFF -> handoff = r.rawOrNull()
            Keys.HANDOFF_BLOCKED -> handoffBlocked = r.boolean()
            Keys.MOVED_FROM -> movedFrom = r.rawOrNull()
            Keys.DELEGATED_FROM -> delegatedFrom = r.rawOrNull()
            Keys.WORKFLOW_RUN -> workflowRun = r.rawOrNull()
            Keys.PROVIDER_INSTANCE_HISTORY -> providerInstanceHistory = r.list { r.string() }
            Keys.OPENS -> opens = r.rawOrNull()
            else -> return false
        }
        return true
    }

    private fun ShellThread.activity(key: Int, r: JsonReader): Boolean {
        when (key) {
            Keys.LATEST_RUN_ID -> latestRunId = r.stringOrNull()
            Keys.LATEST_RUN_REQUESTED_AT -> latestRunRequestedAt = r.stringOrNull()
            Keys.LATEST_RUN_STARTED_AT -> latestRunStartedAt = r.stringOrNull()
            Keys.LATEST_RUN_COMPLETED_AT -> {
                latestRunCompletedAt = r.stringOrNull()
                latestRunCompletedSent = true
            }
            Keys.LATEST_RUN_STOP_REQUESTED -> latestRunStopRequested = r.boolean()
            Keys.LATEST_RUN_BACKGROUND_WAKE -> latestRunBackgroundWake = r.boolean()
            Keys.LATEST_RUN_QUIET -> latestRunQuiet = r.boolean()
            Keys.ACTIVE_RUN_ID -> activeRunId = r.stringOrNull()
            Keys.ACTIVITY_RUN_STARTED_AT -> activityRunStartedAt = r.stringOrNull()
            Keys.ACTIVITY_RUN_STATUS -> {
                activityRunStatus = r.stringOrNull()
                activityRunSent = true
            }
            Keys.BLOCKED_ON_THREAD_WAIT -> blockedOnThreadWait = r.boolean()
            Keys.LAST_ERROR -> lastError = r.stringOrNull()
            Keys.LAST_ERROR_CLASS -> lastErrorClass = r.stringOrNull()
            Keys.LAST_ERROR_CODE -> lastErrorCode = r.stringOrNull()
            Keys.USAGE_LIMIT_RESET_AT -> usageLimitResetAt = r.stringOrNull()
            Keys.PENDING_RUNTIME_REQUEST -> pendingRuntimeRequest = PartReader.pendingRequest(r)
            Keys.PENDING_GUEST_MESSAGE_COUNT -> pendingGuestMessageCount = r.intOrNull()
            Keys.HAS_ACTIONABLE_PROPOSED_PLAN -> hasActionableProposedPlan = r.boolean()
            Keys.PENDING_BACKGROUND_TASKS -> pendingBackgroundTasks = r.rawOrNull()
            Keys.RUNNING_SUBAGENT_COUNT -> runningSubagentCount = r.intOrNull()
            Keys.GOAL -> goal = r.rawOrNull()
            Keys.ITEM_COUNT -> itemCount = r.int()
            Keys.VISIBLE_ITEM_COUNT -> visibleItemCount = r.int()
            else -> return false
        }
        return true
    }

    private fun ShellThread.moments(key: Int, r: JsonReader): Boolean {
        when (key) {
            Keys.LATEST_USER_MESSAGE_AT -> latestUserMessageAt = r.stringOrNull()
            Keys.LATEST_USER_AUTHORED_MESSAGE_AT -> latestUserAuthoredMessageAt = r.stringOrNull()
            Keys.CREATED_AT -> createdAt = r.text()
            Keys.UPDATED_AT -> updatedAt = r.text()
            Keys.ARCHIVED_AT -> archivedAt = r.stringOrNull()
            Keys.SETTLED_OVERRIDE -> settledOverride = r.stringOrNull()
            Keys.SETTLED_AT -> settledAt = r.stringOrNull()
            Keys.UNSETTLED_AT -> unsettledAt = r.stringOrNull()
            Keys.SNOOZED_UNTIL -> snoozedUntil = r.stringOrNull()
            Keys.SNOOZED_AT -> snoozedAt = r.stringOrNull()
            Keys.LIMIT_RECOVERY -> limitRecovery = r.rawOrNull()
            Keys.PINNED_AT -> pinnedAt = r.stringOrNull()
            Keys.AUTO_SETTLE_DISABLED_AT -> autoSettleDisabledAt = r.stringOrNull()
            Keys.PIN_ORDER_KEY -> pinOrderKey = r.stringOrNull()
            Keys.ACTIVE_ORDER_KEY -> activeOrderKey = r.stringOrNull()
            Keys.LAST_VISITED_AT -> lastVisitedAt = r.stringOrNull()
            Keys.TITLE_REGENERATION -> titleRegeneration = r.rawOrNull()
            Keys.DELETED_AT -> deletedAt = r.stringOrNull()
            else -> return false
        }
        return true
    }

    fun project(r: JsonReader): ShellProject {
        val out = ShellProject()
        r.peek()
        val start = r.at
        r.members { out.member(it, r) }
        if (out.id.isEmpty()) r.fail("a project without an id")
        out.contentHash = contentHash(r.s, start, r.at)
        return out
    }

    private fun ShellProject.member(key: Int, r: JsonReader) {
        when (key) {
            Keys.ID -> id = r.string()
            Keys.TITLE -> title = r.text()
            Keys.HAS_CUSTOM_TITLE -> hasCustomTitle = r.boolean()
            Keys.WORKSPACE_ROOT -> workspaceRoot = r.text()
            Keys.REPOSITORY_IDENTITY -> repositoryIdentity = r.rawOrNull()
            Keys.DEFAULT_MODEL_SELECTION -> defaultModelSelection = PartReader.modelSelectionOrNull(r)
            Keys.DEFAULT_THREAD_ENV_MODE -> defaultThreadEnvMode = r.stringOrNull()
            Keys.FAVICON_PATH -> faviconPath = r.stringOrNull()
            Keys.PROJECT_ICON -> projectIcon = r.rawOrNull()
            Keys.SCRIPTS -> scripts = r.rawOrNull()
            Keys.TRACKED_FOLDERS -> trackedFolders = r.rawOrNull()
            Keys.PINNED_AT -> pinnedAt = r.stringOrNull()
            Keys.ARCHIVED_AT -> archivedAt = r.stringOrNull()
            Keys.CREATED_AT -> createdAt = r.text()
            Keys.UPDATED_AT -> updatedAt = r.text()
            else -> r.skip()
        }
    }

    /** 64 bits over the record's text. Never 0, which stands for "not known". */
    private fun contentHash(s: String, start: Int, end: Int): Long {
        var h = -0x340d631b7bdddcdbL
        for (i in start until end) h = (h xor s[i].code.toLong()) * 0x100000001b3L
        h = h xor (h ushr 32)
        return if (h == 0L) 1L else h
    }
}
