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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.issues.Issue
import dev.terncode.feature.issues.IssueHost
import dev.terncode.feature.issues.IssueKey
import dev.terncode.feature.issues.IssueModel
import dev.terncode.feature.issues.IssuePage
import dev.terncode.feature.issues.IssueScope
import dev.terncode.feature.issues.IssuesList
import dev.terncode.feature.issues.IssuesModel
import dev.terncode.feature.issues.LinkedPull
import dev.terncode.feature.issues.NewIssue
import dev.terncode.feature.issues.NewIssuePage
import dev.terncode.feature.pulls.PullCopies
import dev.terncode.feature.pulls.WorkRun
import dev.terncode.live.ForgePlace
import dev.terncode.live.ThreadLinks
import dev.terncode.live.WebLinks
import dev.terncode.nav.Destination
import java.io.File

/** Issues: the list of the command bar's scope, one as `Issues/<key>`, a new one as `Issues/<scope>//new`. */
internal class IssuesFeature(private val app: AppModel) : Feature {
    private var list: IssuesModel? = null
    private val open = Opened<IssueModel>(app)
    private val drafts = Opened<NewIssue>(app)

    @Composable
    override fun Screen(theme: Theme, at: Destination, onBack: () -> Unit) {
        val to = at as? Destination.At ?: return
        val backend = app.phone?.backend ?: return
        val overlays = app.overlays ?: return
        val key = IssueKey.of(to.args) ?: return
        val context = LocalContext.current
        if (key.key.isEmpty()) {
            val model = drafts.of(to) { NewIssue(backend.calls(key.environmentId), key.scope, { app.overlays?.toast(it) }) }
            return NewIssuePage(theme, model, overlays, {
                onBack()
                list?.load(fresh = true)
                app.stack.push(Destination.At(FeatureKey.Issues, *it.args()))
            }, onBack)
        }
        val model = open.of(to) { IssueModel(backend.calls(key.environmentId), key, { app.overlays?.toast(it) }, machines = backend::allCalls) }
        val host = remember(to, context) { Host(app, key, context, onBack) }
        IssuePage(theme, model, overlays, host)
    }

    @Composable
    override fun ScopeList(theme: Theme) {
        val backend = app.phone?.backend ?: return
        val overlays = app.overlays ?: return
        val context = LocalContext.current
        val model = remember { list ?: IssuesModel(app.scope, backend::allCalls, PullCopies(File(context.filesDir, "pull-request-drafts/copies")).issues).also { list = it } }
        val inbox by backend.inbox.state.collectAsState()
        val projects = remember(inbox.projects) { inbox.projects.map { Triple(it.environmentId, it.id, it.name) } }
        IssuesList(theme, model, projects, overlays, WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + PullsFeature.BAR, rememberViews(backend, "issues"), { new(it) }) { app.stack.push(Destination.At(FeatureKey.Issues, *it.args())) }
    }

    private fun new(scope: IssueScope) {
        app.stack.push(Destination.At(FeatureKey.Issues, *IssueKey(scope, "").args(), "new"))
    }

    private class Host(private val app: AppModel, private val key: IssueKey, private val context: Context, private val onBack: () -> Unit) : IssueHost {
        override fun back() = onBack()

        override fun link(address: String) {
            val thread = ThreadLinks.parse(address, key.environmentId)
            val here = app.phone?.backend?.let { WebLinks.destination(it, key.environmentId, key.scope.projectId, address) }
            when {
                thread != null -> app.stack.push(Destination.Thread(thread.environmentId, thread.threadId))
                here != null -> app.stack.push(here)
                address.startsWith("https://") || address.startsWith("http://") || address.startsWith("mailto:") -> start(Intent(Intent.ACTION_VIEW, Uri.parse(address)).addCategory(Intent.CATEGORY_BROWSABLE))
            }
        }

        override fun copy(text: String) {
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Text", text))
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) app.overlays?.toast("Copied")
        }

        override fun share(text: String) = start(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))

        override fun thread(id: String) {
            app.stack.push(Destination.Thread(key.environmentId, id))
        }

        override fun pull(p: LinkedPull) = link(p.url)

        override val pictures by lazy {
            app.phone?.backend?.let { b ->
                val forge = if (key.scope.tracker == "github" || key.scope.tracker == "gitlab") ForgePlace(b.projectPath(key.environmentId, key.scope.projectId), key.scope.scope) else null
                WebProsePictures(b.pictures.of(key.environmentId, forge), PictureSheet(app, context, key.environmentId, forge))
            }
        }

        override fun run(run: WorkRun) {
            app.stack.push(Destination.At(FeatureKey.Workflows, run.environmentId, run.id))
        }

        override fun start(issue: Issue) {
            app.phone?.backend?.giveNew("Work on ${issue.row.url} ")
            app.stack.push(Destination.NewThread(key.environmentId, key.scope.projectId))
        }

        private fun start(intent: Intent) {
            try {
                context.startActivity(intent)
            } catch (_: ActivityNotFoundException) {
                app.overlays?.toast("Nothing on this phone opens that")
            }
        }
    }
}
