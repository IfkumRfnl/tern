package dev.terncode.shell

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.terncode.calls.at
import dev.terncode.calls.flag
import dev.terncode.calls.text
import dev.terncode.calls.value
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.composer.newthread.ProjectRef
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.pulls.AgentTask
import dev.terncode.feature.pulls.AgentTasks
import dev.terncode.feature.pulls.CommitModel
import dev.terncode.feature.pulls.GuideModel
import dev.terncode.feature.pulls.GuidePage
import dev.terncode.feature.pulls.LinkedThread
import dev.terncode.feature.pulls.Pull
import dev.terncode.feature.pulls.PullArtifacts
import dev.terncode.feature.pulls.PullChanges
import dev.terncode.feature.pulls.WorkRun
import dev.terncode.feature.pulls.PullCommit
import dev.terncode.feature.pulls.PullCopies
import dev.terncode.feature.pulls.PullDrafts
import dev.terncode.feature.pulls.PullHost
import dev.terncode.feature.pulls.PullKey
import dev.terncode.feature.pulls.PullModel
import dev.terncode.feature.pulls.PullPage
import dev.terncode.feature.pulls.PullRowHost
import dev.terncode.feature.pulls.PullsList
import dev.terncode.feature.pulls.PullsModel
import dev.terncode.feature.pulls.ReviewersOnce
import dev.terncode.feature.pulls.Terms
import dev.terncode.feature.settings.StoredPart
import dev.terncode.live.Backend
import dev.terncode.live.ContextDesk
import dev.terncode.live.ContextPiece
import dev.terncode.live.ForgePlace
import dev.terncode.live.PullStart
import dev.terncode.live.PullWanted
import dev.terncode.live.ThreadLinks
import dev.terncode.live.WebLinks
import dev.terncode.nav.Destination
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive

/**
 * Pull requests: the list of the command bar's scope, one as `PullRequests/<key>`, its changes as `PullRequests/<key>/changes`,
 * one of its commits as `PullRequests/<key>/commit/<sha>`.
 */
internal class PullsFeature(private val app: AppModel) : Feature {
    private var list: PullsModel? = null

    /** Of the keys on the stack: the page and its changes are one. */
    private val open = HashMap<PullKey, PullModel>()

    private val guides = HashMap<PullKey, GuideModel>()

    /** Review drafts on this device, of every pull request, as T3's `pull-request-drafts/drafts.json`. */
    private var drafts: PullDrafts? = null

    @Composable
    override fun Screen(theme: Theme, at: Destination, onBack: () -> Unit) {
        val to = at as? Destination.At ?: return
        val key = PullKey.of(to.args) ?: return
        val backend = app.phone?.backend ?: return
        val overlays = app.overlays ?: return
        val context = LocalContext.current
        val model = remember(to) {
            open.getOrPut(key) {
                ReviewPrefs.rememberMerge(context)
                PullModel(backend.calls(key.environmentId), key, { app.overlays?.toast(it) }, draftsOf(context), backend::allCalls, seen = { list?.observed(it) })
            }.also {
                // The first activity filter already needs the anchor, including for a previously opened pull.
                dev.terncode.feature.pulls.PullAnchors.follow(it, to[5], to[6])
            }
        }
        DisposableEffect(to) { onDispose { if (app.stack.staying.none { e -> PullKey.of((e.value as? Destination.At)?.args.orEmpty()) == key }) open.remove(key)?.close() } }
        val host = remember(to, context) { Host(app, key, context, onBack) }
        if (to[5] == "guide") return GuidePage(theme, remember(to) { guides.getOrPut(key) { GuideModel(backend.calls(key.environmentId), key) } }, model, to[6].toIntOrNull() ?: -1, host) { app.stack.push(Destination.At(FeatureKey.PullRequests, *key.args(), "guide", it.toString())) }
        if (to[5] == "commit") return PullCommit(theme, remember(to) { CommitModel(backend.calls(key.environmentId), key, to[6]) }, host)
        if (to[5] == "artifacts") return PullArtifacts(theme, model, host)
        if (to[5] == "changes") PullChanges(theme, model, overlays, host) else PullPage(theme, model, overlays, host)
        if (to[5] == "reviewers") ReviewersOnce(model, overlays)
    }

    private fun draftsOf(context: Context): PullDrafts = drafts ?: PullDrafts(File(context.filesDir, "pull-request-drafts/drafts.json")).also { drafts = it }

    @Composable
    override fun ScopeList(theme: Theme) {
        val backend = app.phone?.backend ?: return
        val overlays = app.overlays ?: return
        val context = LocalContext.current
        val model = remember { list ?: PullsModel(app.scope, backend::allCalls, draftsOf(context).copies).also { list = it } }
        DisposableEffect(model) { onDispose(model::rest) }
        val inbox by backend.inbox.state.collectAsState()
        val projects = remember(inbox.projects) { inbox.projects.map { Triple(it.environmentId, it.id, it.name) } }
        val rows = remember(context) { RowHost(app, context) }
        PullsList(theme, model, projects, overlays, WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + BAR, rememberViews(backend, "pulls"), rows) { rows.open(it) }
    }

    /** The menu of a row: its page, and its link handed on, copied, or opened at the host. */
    private class RowHost(private val app: AppModel, private val context: Context) : PullRowHost {
        override fun open(key: PullKey) {
            app.stack.push(Destination.At(FeatureKey.PullRequests, *key.args()))
        }

        override fun reviewers(key: PullKey) {
            app.stack.push(Destination.At(FeatureKey.PullRequests, *key.args(), "reviewers"))
        }

        override fun share(url: String) = start(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url), null))

        override fun copy(url: String) = context.copyText(url) { app.overlays?.toast(it) }

        override val avatars get() = dev.terncode.live.WebPictures.of(context)

        override fun find(typed: String): Boolean {
            val to = app.phone?.backend?.let { WebLinks.typed(it, typed) } ?: return false
            app.stack.push(to)
            return true
        }

        override fun browse(url: String) = start(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))

        private fun start(intent: Intent) {
            try {
                context.startActivity(intent)
            } catch (_: ActivityNotFoundException) {
                app.overlays?.toast("Nothing on this phone opens that")
            }
        }
    }

    private class Host(private val app: AppModel, private val key: PullKey, private val context: Context, private val onBack: () -> Unit) : PullHost {
        override fun back() = onBack()

        override fun link(address: String) {
            val thread = ThreadLinks.parse(address, key.environmentId)
            if (thread != null) return app.stack.push(Destination.Thread(thread.environmentId, thread.threadId)).let { }
            app.phone?.backend?.let { WebLinks.destination(it, key.environmentId, key.projectId, address) }?.let { return app.stack.push(it).let { } }
            if (!address.startsWith("https://") && !address.startsWith("http://") && !address.startsWith("mailto:")) return
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(address)).addCategory(Intent.CATEGORY_BROWSABLE))
            } catch (_: ActivityNotFoundException) {
                app.overlays?.toast("Nothing on this phone opens that")
            }
        }

        override fun copy(text: String) {
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Text", text))
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) app.overlays?.toast("Copied")
        }

        override fun thread(id: String) {
            app.stack.push(Destination.Thread(key.environmentId, id))
        }

        override fun share(url: String) {
            try {
                context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url), null))
            } catch (_: ActivityNotFoundException) {
                app.overlays?.toast("Nothing on this phone opens that")
            }
        }

        override val guide: (() -> Unit)?
            get() = if (app.phone?.backend?.catalog(key.environmentId)?.setting("reviewGuidesEnabled").let { (it as? JsonPrimitive)?.content } == "true") ({ app.stack.push(Destination.At(FeatureKey.PullRequests, *key.args(), "guide")) }) else null

        override fun changes() {
            app.stack.push(Destination.At(FeatureKey.PullRequests, *key.args(), "changes"))
        }

        override fun filter() = ReviewPrefs.filter(context)

        override val avatars get() = dev.terncode.live.WebPictures.of(context)

        override val pictures by lazy {
            app.phone?.backend?.let { b ->
                val forge = ForgePlace(b.projectPath(key.environmentId, key.projectId), key.repository)
                WebProsePictures(b.pictures.of(key.environmentId, forge), PictureSheet(app, context, key.environmentId, forge))
            }
        }

        override fun commit(sha: String) {
            app.stack.push(Destination.At(FeatureKey.PullRequests, *key.args(), "commit", sha))
        }

        override fun other(key: PullKey) {
            app.stack.push(Destination.At(FeatureKey.PullRequests, *key.args()))
        }

        override fun artifacts() {
            app.stack.push(Destination.At(FeatureKey.PullRequests, *key.args(), "artifacts"))
        }

        override fun run(run: WorkRun) {
            app.stack.push(Destination.At(FeatureKey.Workflows, run.environmentId, run.id))
        }

        override val canWatch: Boolean
            get() = app.phone?.backend?.calls(key.environmentId)?.config?.value.at("environment", "capabilities").flag("threadPullRequestWatch")

        /** As T3: the pull request goes with the next message as a context record, and the task's prompt into the field. */
        override fun agent(pull: Pull, task: AgentTask, thread: LinkedThread?, filePath: String?) {
            val backend = app.phone?.backend ?: return
            val prompt = AgentTasks.prompt(task, Terms.of(pull.url))
            if (thread == null) return start(pull) {
                attach(backend, ContextDesk.NEW, pull, filePath)
                if (prompt.isNotEmpty()) backend.giveNew("$prompt ")
            }
            val at = ThreadKey(key.environmentId, thread.id)
            attach(backend, at, pull, filePath)
            if (prompt.isNotEmpty()) backend.give(at, "$prompt ")
            app.stack.push(Destination.Thread(at.environmentId, at.threadId))
        }

        /** Once per pull request and file: asked again, the record that is there stays. */
        private fun attach(backend: Backend, at: ThreadKey, pull: Pull, filePath: String?) {
            val id = UUID.randomUUID().toString()
            val record = AgentTasks.context(pull, id, filePath)
            val same = backend.contexts[at].any { it.record.text("kind") == "review-comment" && it.record.at("pullRequest").text("url") == pull.url && it.record.text("filePath") == record.text("filePath") }
            if (same) return
            backend.contexts.add(at, ContextPiece(id, record.text("label") ?: "PR #${pull.key.number}", record))
        }

        /**
         * A new thread about it, as T3 drafts one (usePullRequestThreads.ts): a worktree on its head branch that is prepared when
         * the thread is sent (`pullRequestReference`), else where the project is.
         */
        private fun start(pull: Pull, fill: () -> Unit) {
            val backend = app.phone?.backend ?: return
            if (backend.projectPath(key.environmentId, key.projectId).isNotEmpty() && pull.head.isNotEmpty()) {
                PullStart.wanted = PullWanted(ProjectRef(key.environmentId, key.projectId), key.repository, key.number, key.host.takeIf { it != "github.com" })
            }
            fill()
            app.stack.push(Destination.NewThread(key.environmentId, key.projectId))
        }
    }

    internal companion object {
        /** The command bar stands over the end of the list. */
        val BAR = 88.dp

        /** The copies of pull requests kept for offline, for Settings' storage page; drafts stay. */
        fun stored(context: Context): StoredPart = PullCopies(File(context.filesDir, "pull-request-drafts/copies")).let { c ->
            StoredPart("Pull requests and issues", "What their lists and pages show offline", { withContext(Dispatchers.IO) { c.bytes() } }) { withContext(Dispatchers.IO) { c.clear() } }
        }
    }
}
