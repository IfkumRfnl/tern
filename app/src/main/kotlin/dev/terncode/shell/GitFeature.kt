package dev.terncode.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalUriHandler
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.files.Place
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.pulls.LinkedPulls
import dev.terncode.feature.git.Beside
import dev.terncode.feature.git.BranchesPage
import dev.terncode.feature.git.CommitPage
import dev.terncode.feature.git.GitHost
import dev.terncode.feature.git.GitLinkedPull
import dev.terncode.feature.git.GitModel
import dev.terncode.feature.git.GitPage
import dev.terncode.live.TurnRepositories
import dev.terncode.live.order
import dev.terncode.live.pullKeyOf
import dev.terncode.live.pullLinks
import dev.terncode.nav.Destination
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.put

/** Git of a folder: `Git/<machine>/<folder>/<thread>/<worktree>/<project folder>/<project>/overview|commit|branches`. */
internal class GitFeature(private val app: AppModel) : Feature {
    /** Of what is on the stack: the pages of one folder are one. */
    private val open = HashMap<List<String>, GitModel>()

    @Composable
    override fun Screen(theme: Theme, at: Destination, onBack: () -> Unit) {
        val to = at as? Destination.At ?: return
        val backend = app.phone?.backend ?: return
        val overlays = app.overlays ?: return
        val links = LocalUriHandler.current
        val key = remember(to) { List(KEY) { to[it] } }
        val model = remember(key) { open.getOrPut(key) { GitModel(backend.calls(to[0]), to[1], to[2], to[3], to[4], Host(app, to[0], to[2]), projectId = to[5]) } }
        DisposableEffect(to) { onDispose { if (app.stack.staying.none { keyOf(it.value) == key }) open.remove(key)?.close() } }
        fun go(page: String) = app.stack.push(Destination.At(FeatureKey.Git, *key.toTypedArray(), page))
        when (to[KEY]) {
            "commit" -> CommitPage(theme, model, overlays, onBack)
            // The folder is another one after a move: back to the thread.
            "branches" -> BranchesPage(theme, model, overlays, onBack) {
                onBack()
                app.stack.pop()
            }
            else -> GitPage(
                theme, model, overlays, { go("commit") }, { go("branches") },
                { if (to[2].isEmpty()) onBack() else app.stack.push(Destination.Changes(to[0], to[2])) },
                { folder -> app.stack.push(Destination.At(FeatureKey.Git, to[0], folder, "", "", folder, to[5], "overview")) },
                { url -> pullKeyOf(url, to[0], to[5])?.let { app.stack.push(Destination.At(FeatureKey.PullRequests, *it.args())) } ?: runCatching { links.openUri(url) } }, onBack,
            )
        }
    }

    private fun keyOf(d: Destination): List<String>? = (d as? Destination.At)?.takeIf { it.feature == FeatureKey.Git.name }?.let { List(KEY) { i -> it[i] } }

    @Composable
    override fun ScopeList(theme: Theme) = Unit

    private class Host(private val app: AppModel, private val environmentId: String, private val threadId: String) : GitHost {
        override fun tell(words: String) {
            app.overlays?.toast(words)
        }

        override suspend fun moved(branch: String, worktree: String?): String? = app.phone?.backend?.calls(environmentId)?.order("thread.metadata.update", threadId) {
            put("branch", branch)
            put("worktreePath", worktree)
        }

        /** From the thread's checkpoints: its screen is below this one, so they are known. */
        override suspend fun changedRepositories(): List<Beside> = withTimeoutOrNull(PATIENCE) {
            suspendCancellableCoroutine { waiting ->
                val backend = app.phone?.backend ?: return@suspendCancellableCoroutine waiting.resume(emptyList())
                backend.on(environmentId, { if (waiting.isActive) waiting.resume(emptyList()) }) { machine ->
                    var watch: AutoCloseable? = null
                    var isDone = false
                    watch = machine.hub.watch(threadId) { state, _ ->
                        val records = state.data?.records
                        if (!isDone && records != null) {
                            isDone = true
                            if (waiting.isActive) waiting.resume(TurnRepositories.changed(records.checkpoints, records.checkpointScopes).map { (name, folder) -> Beside(name, folder) })
                            machine.post { watch?.close() }
                        }
                    }
                    waiting.invokeOnCancellation { machine.post { watch.close() } }
                }
            }
        }.orEmpty()

        override fun linkedPulls(): List<GitLinkedPull> {
            if (threadId.isEmpty()) return emptyList()
            val shell = app.phone?.backend?.inbox?.shell(ThreadKey(environmentId, threadId)) ?: return emptyList()
            return LinkedPulls.lines(pullLinks(environmentId, shell.projectId, shell.pullRequests).map { it.facts }).map {
                GitLinkedPull(it.url, it.title, it.subtitle, if (it.state == "open" && it.isDraft) "draft" else it.state.orEmpty())
            }
        }
    }

    companion object {
        private const val KEY = 6
        private const val PATIENCE = 5_000L

        fun overview(place: Place, worktree: String, root: String, projectId: String) = Destination.At(FeatureKey.Git, place.environmentId, place.folder, place.threadId, worktree, root, projectId, "overview")
    }
}
