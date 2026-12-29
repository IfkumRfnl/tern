// A `pr` prompt link starting on the pull request's branch follows T3 Code
// apps/mobile/src/features/prompt-links/newTaskPromptLink.ts (openProjectDraft: `composerPullRequests.detail`, a worktree
// selection with `pullRequestReference`) and apps/mobile/src/state/threadOutboxDelivery.ts (sendQueuedCreation:
// `git.preparePullRequestThread` when it is sent, then the thread in that worktree) at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.calls.MachineCalls
import dev.terncode.calls.int
import dev.terncode.calls.maybe
import dev.terncode.calls.text
import dev.terncode.calls.trouble
import dev.terncode.calls.value
import dev.terncode.calls.words
import dev.terncode.feature.composer.newthread.ProjectRef
import dev.terncode.feature.composer.sync.Payloads
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * A link asked for a new thread on this pull request of [repository] (`owner/name`), in [project]. [host]: named for every
 * host but GitHub, whose link can match a checkout of its git.cafe mirror (T3 newTaskPromptLink.ts at 678a906e).
 */
internal class PullWanted(val project: ProjectRef, val repository: String, val number: Int, val host: String? = null)

/** The pull request as its machine knows it: the worktree is made for it when the thread is sent, not before. */
internal class GivenPull(val project: ProjectRef, val number: Int, val url: String, val head: String)

internal object PullStart {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private const val DETAIL_MILLIS = 15_000L
    private const val PREPARE_MILLIS = 180_000L

    /** Set by the link, taken by the new-thread screen when it shows that project. */
    @Volatile
    var wanted: PullWanted? = null

    /** The pull request's branch and address, then [done] with it; null when the machine does not know it. Any thread. */
    fun look(backend: Backend, wanted: PullWanted, done: (GivenPull?) -> Unit) = scope.launch {
        val answer = backend.calls(wanted.project.environmentId).ask("pullRequests.detail", buildJsonObject {
            put("projectId", wanted.project.projectId)
            wanted.host?.let { put("host", it) }
            put("repository", wanted.repository)
            put("number", wanted.number)
        }, DETAIL_MILLIS).value
        val head = answer.words("headBranch")
        val url = answer.words("url")
        done(if (answer.int("number") == wanted.number && head.isNotEmpty() && url.isNotEmpty()) GivenPull(wanted.project, wanted.number, url, head) else null)
    }

    /** What preparing its worktree gave: where the thread works, or why it cannot start. */
    sealed interface Prepared {
        class Ready(val workspace: Payloads.Workspace.Existing) : Prepared

        class Trouble(val words: String) : Prepared
    }

    /** The pull request's own worktree in [folder]'s repository, at its head; the same one when asked again. */
    suspend fun prepare(calls: MachineCalls, folder: String, url: String): Prepared {
        val answer = calls.ask("git.preparePullRequestThread", buildJsonObject {
            put("cwd", folder)
            put("reference", url)
            put("mode", "worktree")
        }, PREPARE_MILLIS)
        answer.trouble(calls.name)?.let { return Prepared.Trouble("Not started: $it") }
        val v = answer.value
        val path = v.text("worktreePath")
        if (path.isNullOrEmpty() || v.maybe("isOnPullRequestHead") == false) {
            return Prepared.Trouble("The PR worktree has local changes and could not update to the PR head. Resolve them before trying again.")
        }
        return Prepared.Ready(Payloads.Workspace.Existing(path, v.text("branch")?.ifEmpty { null }))
    }
}
