package dev.terncode.shell

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Text
import dev.terncode.design.components.TopBar
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.IconShape
import dev.terncode.design.icons.Icons
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.nav.Destination

/** What a lazy feature gives the shell: a screen, and for a scope of the command bar a list. */
interface Feature {
    @Composable
    fun Screen(theme: Theme, at: Destination, onBack: () -> Unit)

    @Composable
    fun ScopeList(theme: Theme)
}

enum class FeatureKey { Thread, NewThread, Changes, Usage, Settings, Pairing, Account, PullRequests, Issues, Workflows, Agents, Files, Git, Projects, Terminal, Tasks, Browser, Page, Linked, Palette, Devices }

/** Stands where a feature will be. */
internal class Placeholder(private val title: String, private val icon: IconShape) : Feature {
    @Composable
    override fun Screen(theme: Theme, at: Destination, onBack: () -> Unit) {
        Column(Modifier.fillMaxSize().surface(theme.bg.base).windowInsetsPadding(WindowInsets.statusBars)) {
            TopBar(theme, title, onBack = onBack)
            NotYet(theme, Modifier.weight(1f))
        }
    }

    @Composable
    override fun ScopeList(theme: Theme) = NotYet(theme, Modifier.fillMaxSize())

    @Composable
    private fun NotYet(theme: Theme, modifier: Modifier) {
        Column(
            modifier.fillMaxWidth().padding(horizontal = 32.dp).semantics(mergeDescendants = true) { },
            Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
            Alignment.CenterHorizontally,
        ) {
            Icon(icon, theme.accent.text, Modifier.padding(bottom = 12.dp), size = 28.dp)
            Text("$title is not built yet", Type.titleM, theme.text.secondary)
        }
    }
}

internal fun features(app: AppModel): Map<FeatureKey, () -> Feature> = mapOf(
    FeatureKey.Thread to { ThreadFeature(app) },
    FeatureKey.NewThread to { NewThread(app) },
    FeatureKey.Changes to { ChangesFeature(app) },
    FeatureKey.Usage to { UsageFeature(app) },
    FeatureKey.Settings to { SettingsFeature(app) },
    FeatureKey.Pairing to { PairingFeature(app) },
    FeatureKey.Files to { FilesFeature(app) },
    FeatureKey.Git to { GitFeature(app) },
    FeatureKey.Projects to { ProjectsFeature(app) },
    FeatureKey.Terminal to { TerminalFeature(app) },
    FeatureKey.Tasks to { TasksFeature(app) },
    FeatureKey.Browser to { BrowserFeature(app) },
    FeatureKey.Page to { PageFeature(app) },
    FeatureKey.Linked to { LinkedFeature(app) },
    FeatureKey.Palette to { PaletteFeature(app) },
    FeatureKey.Devices to { DevicesFeature(app) },
    FeatureKey.Agents to { AgentsFeature(app) },
    FeatureKey.Account to { AccountFeature(app) },
    FeatureKey.PullRequests to { PullsFeature(app) },
    FeatureKey.Issues to { IssuesFeature(app) },
    FeatureKey.Workflows to { WorkflowsFeature(app) },
)
