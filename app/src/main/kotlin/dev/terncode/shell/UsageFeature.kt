package dev.terncode.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.usage.UsageModel
import dev.terncode.feature.usage.UsagePage
import dev.terncode.nav.Destination

internal class UsageFeature(private val app: AppModel) : Feature {
    /** What was read stays for the next visit. */
    private var model: UsageModel? = null

    @Composable
    override fun Screen(theme: Theme, at: Destination, onBack: () -> Unit) {
        val backend = app.phone?.backend ?: return
        val overlays = app.overlays ?: return
        val it = remember { model ?: UsageModel(app.scope) { backend.allCalls() }.also { model = it } }
        DisposableEffect(it) { onDispose(it::rest) }
        val prefs by backend.prefs.prefs.collectAsState()
        UsagePage(theme, it, overlays, onBack, prefs.limitsUsed)
    }

    @Composable
    override fun ScopeList(theme: Theme) = Unit
}
