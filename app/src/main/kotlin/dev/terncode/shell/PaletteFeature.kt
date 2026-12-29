package dev.terncode.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import dev.terncode.feature.inbox.search.HostAction
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.inbox.InboxHost
import dev.terncode.feature.inbox.InboxModel
import dev.terncode.feature.inbox.InboxTarget
import dev.terncode.feature.inbox.PaletteScreen
import dev.terncode.feature.inbox.model.Scope
import dev.terncode.nav.Destination

/** Search and commands over whatever is in front. */
internal class PaletteFeature(private val app: AppModel) : Feature {
    @Composable
    override fun Screen(theme: Theme, at: Destination, onBack: () -> Unit) {
        val overlays = app.overlays ?: return
        val context = LocalContext.current
        val model = remember { InboxModel(app.inbox.source, Host(at, context)) }
        val active = remember { derivedStateOf { app.stack.top.value == at } }
        PaletteScreen(theme, model, overlays, active) { if (app.stack.top.value == at) onBack() }
    }

    private inner class Host(private val at: Destination, private val context: android.content.Context) : InboxHost {
        /** Of the screen the palette stands over. */
        override fun actions(): List<HostAction> {
            val all = app.stack.staying
            val i = all.indexOfLast { it.value == at }
            return app.paletteActions(all.getOrNull(if (i < 0) all.lastIndex else i - 1)?.value, context)
        }

        override fun open(target: InboxTarget) {
            app.stack.remove(at)
            app.open(target)
        }

        override fun pasted(text: String) = app.pasted(text)

        @Composable
        override fun ScopeList(theme: Theme, scope: Scope) = Unit
    }

    @Composable
    override fun ScopeList(theme: Theme) = Unit
}
