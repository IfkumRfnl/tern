// Words and choices follow T3 Code apps/mobile/src/features/connection/PullRequestRoutingSettings.tsx at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import dev.terncode.design.components.CardGroup
import dev.terncode.design.components.HeaderPlace
import dev.terncode.design.components.SectionHeader
import dev.terncode.design.components.Text
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.Choice
import dev.terncode.design.page.PageWords
import dev.terncode.design.page.choose
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import kotlinx.coroutines.launch

/** What one machine's source control access may be used for by the others. */
enum class PullRoutes(val label: String, val words: String) {
    Off("Off", "Keep source control requests on this environment."),
    Read("Read PRs", "Share PR data with other enabled environments."),
    Act("Read and act", "Actions may use broader source control permissions than the original environment."),
}

@Composable
internal fun PullRoutingGroup(theme: Theme, all: List<MachineRow>, source: MachinesSource, overlays: Overlays) {
    val scope = rememberCoroutineScope()
    fun ask(m: MachineRow) = overlays.choose(m.name, PullRoutes.entries.map { Choice(it, it.label, it.words, selected = it == m.pullRoutes) }) { to ->
        scope.launch { if (!source.routePulls(m.id, to)) overlays.toast("Could not save pull request routing permission") }
    }
    Column {
        SectionHeader(theme, "Pull request routing", place = HeaderPlace.Group)
        CardGroup(theme) {
            Column {
                all.forEachIndexed { i, m -> SettingRow(theme, m.name, "", i > 0, onClick = { ask(m) }) { Text(m.pullRoutes.label, Type.bodyM, theme.text.secondary) } }
            }
        }
        PageWords(theme, "Choose environments you trust to share PR data and use each other's source control access. Enable both environments. This applies only to this client.")
    }
}
