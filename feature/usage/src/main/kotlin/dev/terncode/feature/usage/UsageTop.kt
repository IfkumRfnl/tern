// The machine filter and the access card follow T3 Code apps/mobile/src/features/usage/UsageRouteScreen.tsx (environment
// filter) and UsageAccessCard.tsx at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.usage

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.CardGroup
import dev.terncode.design.components.Chip
import dev.terncode.design.components.ChipTone
import dev.terncode.design.components.HeaderPlace
import dev.terncode.design.components.ListRow
import dev.terncode.design.components.SectionHeader
import dev.terncode.design.components.Text
import dev.terncode.design.components.Toggle
import dev.terncode.design.components.divider
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.IconShape
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.overlay.SheetHeader
import dev.terncode.design.overlay.sheetBottom
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type

/** Above every tab: what is left out now, and agents T3 asks to read. */
internal fun LazyListScope.usageTop(theme: Theme, model: UsageModel, overlays: Overlays) {
    if (model.isFiltered) item("filtered") { Filtered(theme, model) }
    if (model.asks.isNotEmpty()) item("access") { AccessCard(theme, model, overlays) }
}

@Composable
private fun Filtered(theme: Theme, model: UsageModel) = Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
    val machines = model.choices
    model.selected?.let { of -> Chip(theme, machines.filter { it.first in of }.let { if (it.size == 1) it[0].second else "${it.size} of ${machines.size} machines" }, tone = ChipTone.Accent, icon = Icons.Close) { model.pick(null) } }
    if (model.tab != UsageTab.Limits && model.hidden.isNotEmpty()) Chip(theme, (PROVIDERS - model.hidden).values.let { if (it.isEmpty()) "No agent" else if (it.size <= 2) it.joinToString(", ") else "${it.size} of ${PROVIDERS.size} agents" }, tone = ChipTone.Accent, icon = Icons.Close) { model.provider(null) }
}

/** T3's filter menu: machines, and away from the limits the agents. It stays open, so that several can be set. */
internal fun Overlays.usageFilters(model: UsageModel) {
    openSheet("Filters") { sheet ->
        Column(Modifier.fillMaxWidth().sheetBottom(8.dp)) {
            SheetHeader(theme, "Filters") { Button(theme, "Done", kind = ButtonKind.Quiet, small = true) { sheet.close() } }
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
                val machines = model.choices
                if (machines.size > 1) {
                    Pick(theme, "All machines", model.selected == null) { model.pick(null) }
                    for ((id, name) in machines) Pick(theme, name, model.selected.let { it == null || id in it }, Icons.Laptop) { model.pick(id) }
                }
                if (model.tab != UsageTab.Limits) {
                    SectionHeader(theme, "Agents", place = HeaderPlace.Sheet)
                    Pick(theme, "All agents", model.hidden.isEmpty()) { model.provider(null) }
                    for ((kind, name) in PROVIDERS) Pick(theme, name, kind !in model.hidden) { model.provider(kind) }
                }
            }
        }
    }
}

@Composable
private fun Pick(theme: Theme, name: String, on: Boolean, icon: IconShape? = null, onClick: () -> Unit) =
    ListRow(theme, name, Modifier.semantics { selected = on }, icon, onClick = onClick) { if (on) Icon(Icons.Check, theme.accent.text, size = 18.dp) }

/** T3's "Show agent usage?": a switch per agent, then Allow or Don't allow for all of them at once. */
@Composable
private fun AccessCard(theme: Theme, model: UsageModel, overlays: Overlays) {
    var declined by remember { mutableStateOf(emptySet<String>()) }
    val asks = model.asks
    val several = asks.mapTo(HashSet()) { it.environmentId }.size > 1
    Column(Modifier.padding(top = 8.dp)) {
        Text("Show agent usage?", Type.titleM, theme.text.primary, Modifier.padding(horizontal = 20.dp))
        Text("T3 Code reads these from each agent, system-wide. Pick which agents to allow.", Type.bodyM, theme.text.secondary, Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 10.dp))
        CardGroup(theme) {
            Column {
                asks.forEachIndexed { i, a ->
                    val on = a.key !in declined
                    ListRow(theme, a.name, if (i > 0) Modifier.divider(theme, 16.dp) else Modifier, sub = if (several) "${a.machine} · ${a.reads}" else a.reads) {
                        Toggle(theme, on, a.name) { declined = if (it) declined - a.key else declined + a.key }
                    }
                }
            }
        }
        Text("You can change this for each agent in T3's web or desktop Settings → Providers.", Type.labelM, theme.text.tertiary, Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp)) {
            Button(theme, "Don't allow", Modifier.weight(1f), enabled = !model.busy) { model.answer(false, declined, overlays::toast) }
            Button(theme, "Allow", Modifier.weight(1f), ButtonKind.Primary, enabled = !model.busy && declined.size < asks.size) { model.answer(true, declined, overlays::toast) }
        }
    }
}
