package dev.terncode.feature.composer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.icons.AccountIcon
import dev.terncode.design.icons.Brands
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.design.tokens.bar
import dev.terncode.design.tokens.edge
import dev.terncode.design.tokens.tabular
import dev.terncode.feature.composer.model.SubagentBar
import dev.terncode.feature.composer.model.subagentStatusWords
import dev.terncode.feature.composer.settings.RunControl
import kotlinx.coroutines.delay

/**
 * T3's `ProviderSubagentBar` (apps/mobile/src/features/threads/ProviderSubagentBar.tsx at 2fe9f932): in the composer's place for a
 * provider's own subagent. Its model, how it stands, and "Open parent". It takes no messages.
 */
@Composable
internal fun SubagentBarView(theme: Theme, run: RunControl, bar: SubagentBar, onOpenParent: () -> Unit) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    if (bar.live) LaunchedEffect(bar) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1_000 - now % 1_000)
        }
    }
    val model = run.model
    val effort = run.effort?.value.orEmpty()
    val status = subagentStatusWords(bar, now)
    val described = if (effort.isEmpty()) model.shown else "${model.shown}, $effort"
    Row(
        Modifier.fillMaxWidth().surface(theme.bar, theme.edge, Radius.bar).defaultMinSize(minHeight = 56.dp).padding(start = 14.dp, end = 6.dp),
        Arrangement.spacedBy(8.dp),
        Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).clearAndSetSemantics { contentDescription = "$described subagent, $status. It runs on its own and cannot take messages." }.padding(vertical = 8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                AccountIcon(theme, Brands.of(run.models.catalog.driver(model.key), model.key.model), run.models.badges[model.key.instanceId], size = 16.dp, ring = theme.bar)
                Text(model.shown, Type.labelL, theme.text.primary, Modifier.weight(1f, fill = false), maxLines = 1)
                if (effort.isNotEmpty()) Text(effort, Type.labelM, theme.text.secondary, maxLines = 1)
            }
            Text("$status · Runs on its own", Type.labelM.tabular(), theme.text.secondary, maxLines = 1)
        }
        if (bar.parentId != null) Button(theme, "Open parent", small = true, onClick = onOpenParent)
    }
}
