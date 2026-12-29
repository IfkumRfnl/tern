package dev.terncode.shell

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.files.Place
import dev.terncode.feature.projects.AddProjectPage
import dev.terncode.feature.projects.Project
import dev.terncode.feature.projects.ProjectHost
import dev.terncode.feature.projects.ProjectPage
import dev.terncode.feature.projects.Projects
import dev.terncode.feature.projects.ProjectsPage
import dev.terncode.feature.settings.ScopeProject
import dev.terncode.feature.settings.SettingsPage
import dev.terncode.live.callsPinnedFirst
import dev.terncode.nav.Destination

/** Projects: the list as `Projects`, `Projects/add/<machine>`, one as `Projects/one/<machine>/<id>`. */
internal class ProjectsFeature(private val app: AppModel) : Feature {
    private val models = Opened<Projects>(app)

    @Composable
    override fun Screen(theme: Theme, at: Destination, onBack: () -> Unit) {
        val to = at as? Destination.At ?: return
        val backend = app.phone?.backend ?: return
        val overlays = app.overlays ?: return
        val context = LocalContext.current.applicationContext
        // T3 #49354: pinned machines come first where one is picked, then by name.
        val model = models.of(to) { Projects(backend::callsPinnedFirst, backend.projectList, { app.overlays?.toast(it) }, cloned = { m, address -> AppAccess.suggest(app, context, m, address) }) }
        when (to[0]) {
            "add" -> AddProjectPage(theme, model, overlays, to[1], { p ->
                onBack()
                host.newThread(p)
            }, onBack)
            "one" -> ProjectPage(theme, model, to[1], to[2], overlays, host, onBack)
            else -> ProjectsPage(theme, model, { app.stack.push(add("")) }, { app.stack.push(Destination.At(FeatureKey.Projects, "one", it.environmentId, it.id)) }, onBack)
        }
    }

    private val host = object : ProjectHost {
        override fun newThread(p: Project) {
            app.stack.push(Destination.NewThread(p.environmentId, p.id))
        }

        override fun files(p: Project) {
            app.stack.push(FilesFeature.tree(Place(p.environmentId, p.folder, "")))
        }

        override fun git(p: Project) {
            app.stack.push(GitFeature.overview(Place(p.environmentId, p.folder, ""), "", p.folder, p.id))
        }

        override fun settings(p: Project) {
            app.settingsOf = ScopeProject(p.environmentId, p.id, p.title)
            app.stack.push(Destination.At(FeatureKey.Settings, SettingsPage.Threads.name))
        }
    }

    @Composable
    override fun ScopeList(theme: Theme) = Unit

    companion object {
        fun add(environmentId: String) = Destination.At(FeatureKey.Projects, "add", environmentId)
    }
}
