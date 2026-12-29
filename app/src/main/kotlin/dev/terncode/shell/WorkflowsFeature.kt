package dev.terncode.shell

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import dev.terncode.calls.int
import dev.terncode.calls.text
import dev.terncode.calls.words
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.issues.IssueKey
import dev.terncode.feature.issues.IssueScope
import dev.terncode.feature.pulls.PullKey
import dev.terncode.feature.workflows.RunModel
import dev.terncode.feature.workflows.RunPage
import dev.terncode.feature.workflows.Subject
import dev.terncode.feature.workflows.WorkflowHost
import dev.terncode.feature.workflows.WorkflowsList
import dev.terncode.feature.workflows.WorkflowsModel
import dev.terncode.nav.Destination

/** Workflow runs: the list of the command bar's scope, one as `Workflows/<machine>/<run>`. */
internal class WorkflowsFeature(private val app: AppModel) : Feature {
    private var list: WorkflowsModel? = null
    private val open = Opened<RunModel>(app)

    private fun list(context: Context): WorkflowsModel? {
        val backend = app.phone?.backend ?: return null
        return list ?: WorkflowsModel(app.scope, backend::allCalls, { app.overlays?.toast(it) }, ReviewPrefs.questionKind(context)) { ReviewPrefs.keepQuestionKind(context, it) }.also { list = it }
    }

    @Composable
    override fun Screen(theme: Theme, at: Destination, onBack: () -> Unit) {
        val to = at as? Destination.At ?: return
        val backend = app.phone?.backend ?: return
        val overlays = app.overlays ?: return
        val model = open.of(to) { RunModel(backend.calls(to[0]), to[1]) }
        RunPage(theme, list(LocalContext.current.applicationContext) ?: return, model, to[0], to[1], overlays, host(), onBack)
    }

    @Composable
    override fun ScopeList(theme: Theme) {
        val overlays = app.overlays ?: return
        WorkflowsList(theme, list(LocalContext.current.applicationContext) ?: return, overlays, host(), WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + PullsFeature.BAR)
    }

    @Composable
    private fun host(): WorkflowHost {
        val context = LocalContext.current
        return remember(context) {
            object : WorkflowHost {
                override fun run(environmentId: String, id: String) {
                    app.stack.push(Destination.At(FeatureKey.Workflows, environmentId, id))
                }

                override fun thread(environmentId: String, id: String) {
                    app.stack.push(Destination.Thread(environmentId, id))
                }

                override fun subject(environmentId: String, s: Subject) {
                    val a = s.address
                    when {
                        s.kind == "issue" && a.text("tracker") != null -> app.stack.push(Destination.At(FeatureKey.Issues, *IssueKey(IssueScope(environmentId, a.words("projectId"), a.words("tracker"), a.words("host"), a.words("scope")), a.words("key")).args()))
                        s.kind == "pullRequest" && a.int("number") > 0 -> app.stack.push(Destination.At(FeatureKey.PullRequests, *PullKey(environmentId, a.words("projectId"), a.words("host"), a.words("repository"), a.int("number")).args()))
                        s.kind == "thread" && a.text("threadId") != null -> thread(environmentId, a.words("threadId"))
                        s.url.isNotEmpty() -> link(s.url)
                    }
                }

                override fun link(address: String) {
                    if (!address.startsWith("https://") && !address.startsWith("http://")) return
                    try {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(address)).addCategory(Intent.CATEGORY_BROWSABLE))
                    } catch (_: ActivityNotFoundException) {
                        app.overlays?.toast("Nothing on this phone opens that")
                    }
                }
            }
        }
    }
}
