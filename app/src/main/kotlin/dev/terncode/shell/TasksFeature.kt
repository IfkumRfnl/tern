package dev.terncode.shell

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import dev.terncode.calls.flag
import dev.terncode.calls.list
import dev.terncode.calls.long
import dev.terncode.calls.value
import dev.terncode.calls.words
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.tasks.TaskHost
import dev.terncode.feature.tasks.TaskModel
import dev.terncode.feature.tasks.TaskPage
import dev.terncode.feature.tasks.TaskProject
import dev.terncode.feature.tasks.Tasks
import dev.terncode.feature.tasks.TasksPage
import dev.terncode.live.Backend
import dev.terncode.live.ProjectDefaults
import dev.terncode.nav.Destination
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Scheduled tasks: the list as `Tasks`, one as `Tasks/<machine>/<id>`, a new one without an id. */
internal class TasksFeature(private val app: AppModel) : Feature {
    private val models = Opened<Tasks>(app)

    @Composable
    override fun Screen(theme: Theme, at: Destination, onBack: () -> Unit) {
        val to = at as? Destination.At ?: return
        val backend = app.phone?.backend ?: return
        val overlays = app.overlays ?: return
        val context = LocalContext.current
        val model = models.of(to) { Tasks(backend::allCalls, { app.overlays?.toast(it) }) }
        val host = remember(to, context) { Host(app, backend, context) }
        if (to[0].isEmpty()) TasksPage(theme, model, overlays, host, onBack) else TaskPage(theme, model, to[0], to[1], overlays, host, onBack)
    }

    @Composable
    override fun ScopeList(theme: Theme) = Unit

    private class Host(private val app: AppModel, private val backend: Backend, private val context: Context) : TaskHost {
        override fun projects(environmentId: String) = backend.projectList.value.filter { it.environmentId == environmentId && !it.archived }.sortedBy { it.title.lowercase() }.map { TaskProject(it.environmentId, it.id, it.title, it.mark) }

        override fun models(environmentId: String): List<TaskModel> {
            val c = backend.catalog(environmentId)
            return c.catalog.models.filter { it.key !in c.hidden }.map { m -> TaskModel(m.key.instanceId, m.key.model, m.name, c.catalog.instances.firstOrNull { it.id == m.key.instanceId }?.name.orEmpty()) }
        }

        // T3 `scheduledTaskDefaultModel`: the project's own, then the machine's, then the first.
        override fun defaultModel(environmentId: String, projectId: String): TaskModel? {
            ProjectDefaults.model(backend, environmentId, projectId)?.let { own -> models(environmentId).firstOrNull { it.instanceId == own.instanceId && it.model == own.model } }?.let { return it }
            val d = backend.catalog(environmentId).defaults.model
            return models(environmentId).let { all -> all.firstOrNull { it.instanceId == d.instanceId && it.model == d.model } ?: all.firstOrNull() }
        }

        override fun threads(environmentId: String, projectId: String) =
            backend.inbox.state.value.sections.flatMap { it.rows }.filter { it.key.environmentId == environmentId && it.project.id == projectId }.distinctBy { it.key }.map { it.key.threadId to it.title }

        override suspend fun branches(environmentId: String, projectId: String): List<String> {
            val folder = backend.projectPath(environmentId, projectId).ifEmpty { return emptyList() }
            val all = ArrayList<String>()
            var from: Long? = null
            // So that the search finds any of them, not only one of the latest hundred.
            for (page in 0 until 5) {
                val json = backend.calls(environmentId).ask("vcs.listRefs", buildJsonObject {
                    put("cwd", folder)
                    put("refKind", "local")
                    put("limit", 100)
                    from?.let { put("cursor", it) }
                }).value ?: break
                json.list("refs").filter { !it.flag("isRemote") }.mapTo(all) { it.words("name") }
                from = json.long("nextCursor") ?: break
            }
            return all.distinct()
        }

        override suspend fun defaultBranch(environmentId: String, projectId: String): String {
            val folder = backend.projectPath(environmentId, projectId).ifEmpty { return "main" }
            val refs = backend.calls(environmentId).ask("vcs.listRefs", buildJsonObject {
                put("cwd", folder)
                put("limit", 100)
            }).value.list("refs")
            val names = refs.map { it.words("name") }
            return refs.firstOrNull { it.flag("isDefault") }?.words("name") ?: listOf("main", "master").firstNotNullOfOrNull { n -> names.firstOrNull { it == n || it == "origin/$n" } } ?: "main"
        }

        override fun openThread(environmentId: String, id: String) {
            app.stack.push(Destination.Thread(environmentId, id))
        }

        override fun edit(environmentId: String, id: String) {
            app.stack.push(Destination.At(FeatureKey.Tasks, environmentId, id))
        }

        override fun copy(text: String) {
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Text", text))
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) app.overlays?.toast("Copied")
        }
    }
}
