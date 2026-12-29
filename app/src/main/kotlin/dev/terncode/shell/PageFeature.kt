package dev.terncode.shell

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.terncode.design.picture.ZoomedPicture
import dev.terncode.BuildConfig
import dev.terncode.design.components.TopBar
import dev.terncode.design.components.surface
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.render.McpAppView
import dev.terncode.feature.render.McpModel
import dev.terncode.feature.render.RenderedPage
import dev.terncode.live.Backend
import dev.terncode.nav.Destination

/** A page an agent made, as large as the screen: `Page/<machine>/<attachment>/<title>`. */
internal class PageFeature(private val app: AppModel) : Feature {
    @Composable
    override fun Screen(theme: Theme, at: Destination, onBack: () -> Unit) {
        val to = at as? Destination.At ?: return
        val backend = app.phone?.backend ?: return
        val context = LocalContext.current
        if (to[1] == McpPages.MARK) return App(theme, to, backend, onBack)
        Column(Modifier.fillMaxSize().surface(theme.bg.base).windowInsetsPadding(WindowInsets.statusBars)) {
            TopBar(theme, to[2], onBack = onBack)
            if (to[1].isEmpty()) return@Column Diagram(theme, to[2] == "Formula", to[3], Modifier.weight(1f).fillMaxWidth())
            RenderedPage(theme, to[1], { backend.files.attachment(to[0], to[1], to[2]) }, nested = false, Modifier.weight(1f).fillMaxWidth().padding(horizontal = 8.dp).windowInsetsPadding(WindowInsets.navigationBars)) { address ->
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(address)).addCategory(Intent.CATEGORY_BROWSABLE))
                } catch (_: ActivityNotFoundException) {
                    app.overlays?.toast("Nothing on this phone opens that")
                }
            }
        }
    }

    @Composable
    private fun App(theme: Theme, to: Destination.At, backend: Backend, onBack: () -> Unit) {
        val context = LocalContext.current
        val model = apps.of(to) { Shown(McpModel(McpPages.of(to), to[3], backend.calls(to[0]), McpPages(app, context.applicationContext, to[0], to[3], null), app.scope, "Tern ${BuildConfig.VERSION_NAME}", large = true) { app.stack.remove(to) }) }.model
        Column(Modifier.fillMaxSize().surface(theme.bg.base).windowInsetsPadding(WindowInsets.statusBars)) {
            TopBar(theme, to[2], onBack = onBack)
            McpAppView(theme, model, Modifier.weight(1f).fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime)), large = true)
        }
    }

    private class Shown(val model: McpModel) : AutoCloseable {
        override fun close() = model.close()
    }

    private val apps = Opened<Shown>(app)

    @Composable
    private fun Diagram(theme: Theme, isMath: Boolean, source: String, modifier: Modifier) {
        val activity = LocalActivity.current ?: return
        var picture by remember(source, theme.dark) { mutableStateOf(app.diagrams.now(isMath, source, theme.dark)) }
        LaunchedEffect(source, theme.dark) { if (picture == null) picture = app.diagrams.draw(activity, isMath, source, theme.dark) }
        picture?.let { ZoomedPicture(it, null, modifier) }
    }

    @Composable
    override fun ScopeList(theme: Theme) = Unit
}
