package dev.terncode.feature.git

import androidx.compose.runtime.Immutable
import dev.terncode.calls.flag
import dev.terncode.calls.get
import dev.terncode.calls.int
import dev.terncode.calls.list
import dev.terncode.calls.maybe
import dev.terncode.calls.text
import dev.terncode.calls.words
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

@Immutable
data class ChangedFile(val path: String, val added: Int, val removed: Int)

@Immutable
data class OpenPull(val number: Int, val title: String, val url: String, val isOpen: Boolean, val state: String)

/** What `subscribeVcsStatus` says of a folder. [hasRemote]: whether the part about the remote has come. */
@Immutable
data class GitStatus(
    val isRepo: Boolean,
    val branch: String?,
    val isDefault: Boolean,
    val hasPrimaryRemote: Boolean,
    val hasChanges: Boolean,
    val files: List<ChangedFile>,
    val hasRemote: Boolean,
    val hasUpstream: Boolean,
    val ahead: Int,
    val behind: Int,
    val aheadOfDefault: Int?,
    val pull: OpenPull?,
    /** "PR" or "MR" or what else the host calls it. */
    val term: String,
) {
    val openPull: OpenPull? get() = pull?.takeIf { it.isOpen }
    val added: Int get() = files.sumOf { it.added }
    val removed: Int get() = files.sumOf { it.removed }

    /** What stands as the page's name. */
    val title: String get() = branch ?: if (isRepo) "Detached HEAD" else "Git"

    /** Why it cannot be done; null when it can. */
    val whyNoCommit: String? get() = if (!hasChanges) "Nothing has changed" else null
    val whyNoPush: String?
        get() = when {
            branch == null -> "Not on a branch"
            hasChanges -> "Commit the changes first"
            behind > 0 -> "Behind the remote: pull first"
            !hasPrimaryRemote -> "There is no \"origin\" remote"
            ahead <= 0 -> "No commits to push"
            else -> null
        }
    val whyNoPull: String?
        get() = when {
            branch == null -> "Not on a branch"
            !hasPrimaryRemote -> "There is no \"origin\" remote"
            (aheadOfDefault ?: ahead) <= 0 -> "No commits to open it with"
            behind > 0 -> "Behind the remote: pull first"
            else -> null
        }

    /** The one thing that is next; null when nothing is. */
    val next: GitAction?
        get() = when {
            branch == null || !isRepo -> null
            hasChanges -> if (behind > 0 || !hasPrimaryRemote) GitAction.Commit else if (openPull != null || isDefault) GitAction.CommitPush else GitAction.CommitPushPull
            !hasUpstream && !hasPrimaryRemote -> null
            ahead > 0 && behind > 0 -> null
            behind > 0 -> GitAction.Pull
            // T3 09cd4ee59: an upstream of another name is not a remote to push to.
            !hasPrimaryRemote -> null
            ahead > 0 -> if (openPull != null || isDefault) GitAction.Push else GitAction.CreatePull
            openPull == null && !isDefault && hasUpstream && (aheadOfDefault ?: 0) > 0 -> GitAction.CreatePull
            else -> null
        }

    fun label(a: GitAction): String = when (a) {
        GitAction.Commit -> "Commit"
        GitAction.Push -> "Push"
        GitAction.CreatePull -> if (ahead > 0) "Push and create $term" else "Create $term"
        GitAction.CommitPush -> "Commit and push"
        GitAction.CommitPushPull -> "Commit, push and create $term"
        GitAction.Pull -> "Pull"
    }

    val summary: String
        get() = if (!isRepo) "Not a git repository" else listOfNotNull(
            if (hasChanges) count(files.size, "file") + " changed" else "Clean",
            "$ahead ahead".takeIf { ahead > 0 },
            "$behind behind".takeIf { behind > 0 },
            openPull?.let { "$term #${it.number} open" },
        ).joinToString(" · ")

    companion object {
        private val Nothing = GitStatus(true, null, false, false, false, emptyList(), false, false, 0, 0, null, null, "PR")

        /** [before] keeps what an event does not speak of. */
        fun after(before: GitStatus?, event: JsonElement): GitStatus? {
            val e = event as? JsonObject ?: return before
            val local = e["local"] as? JsonObject
            val remote = e["remote"] as? JsonObject
            val base = before ?: Nothing
            val one = if (local == null) base else base.copy(
                isRepo = local.flag("isRepo"), branch = local.text("refName"), isDefault = local.flag("isDefaultRef"),
                hasPrimaryRemote = local.flag("hasPrimaryRemote"), hasChanges = local.flag("hasWorkingTreeChanges"),
                files = local["workingTree"].list("files").map { ChangedFile(it.words("path"), it.int("insertions"), it.int("deletions")) },
                term = termOf(local["sourceControlProvider"].text("kind")),
            )
            if (!e.containsKey("remote")) return one
            if (remote == null) return one.copy(hasRemote = false, hasUpstream = false, ahead = 0, behind = 0, aheadOfDefault = null, pull = null)
            val pr = remote["pr"] as? JsonObject
            return one.copy(
                hasRemote = true, hasUpstream = remote.flag("hasUpstream"), ahead = remote.int("aheadCount"), behind = remote.int("behindCount"),
                aheadOfDefault = if (remote["aheadOfDefaultCount"] == null) null else remote.int("aheadOfDefaultCount"),
                pull = pr?.let { OpenPull(it.int("number"), it.words("title"), it.words("url"), it.text("state") == "open", it.words("state")) },
            )
        }

        fun termOf(kind: String?): String = if (kind == "gitlab") "MR" else "PR"
    }
}

enum class GitAction(val wire: String) { Commit("commit"), Push("push"), CreatePull("create_pr"), CommitPush("commit_push"), CommitPushPull("commit_push_pr"), Pull("") }

@Immutable
data class Branch(val name: String, val isCurrent: Boolean, val isDefault: Boolean, val isRemote: Boolean, val worktree: String?)

internal fun count(n: Int, what: String) = if (n == 1) "1 $what" else "$n ${what}s"

/** Lower case, only what a branch may hold, `feature/` unless it has a folder. */
internal fun branchName(raw: String): String {
    val clean = raw.trim().lowercase().replace(Regex("['\"`]"), "").replace(Regex("[^a-z0-9/_-]+"), "-").replace(Regex("/+"), "/").replace(Regex("-+"), "-").trim('-', '/', '_')
    return if (clean.isEmpty() || '/' in clean) clean else "feature/$clean"
}

internal fun freeName(taken: Set<String>): String {
    if ("feature/update" !in taken) return "feature/update"
    var n = 2
    while ("feature/update-$n" in taken) n++
    return "feature/update-$n"
}

/** One of the thread's pull requests: `PR #12`, `Open · Its title`. [phase]: open, draft, merged or closed; empty until the host has read it. */
data class GitLinkedPull(val url: String, val title: String, val subtitle: String, val phase: String)
