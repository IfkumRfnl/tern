// The notice follows T3 Code apps/mobile/src/features/settings (SettingsServerControlsRouteScreen.tsx) and the list of allowed
// tools packages/client-runtime/src/state/sharedSettings.ts at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.get
import dev.terncode.calls.list
import dev.terncode.calls.text
import dev.terncode.calls.words
import dev.terncode.design.components.Button
import dev.terncode.design.components.CardGroup
import dev.terncode.design.components.HeaderPlace
import dev.terncode.design.components.SectionHeader
import dev.terncode.design.components.Text
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** What a lab is. Put away once, for good. */
@Composable
fun LabsNotice(theme: Theme, onDismiss: () -> Unit) = CardGroup(theme, Modifier.padding(top = 8.dp)) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, top = 12.dp, end = 12.dp, bottom = 12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Icon(Icons.Warning, theme.status.warning)
        Column(Modifier.weight(1f)) {
            Text("These are EXPERIMENTAL features.", Type.bodyM, theme.text.primary)
            Text("Things here can break, change and disappear at any point", Type.labelM, theme.text.tertiary)
        }
        Button(theme, "Dismiss", small = true, onClick = onDismiss)
    }
}

/** A tool of T3 Code that Codex may use without asking, on one machine. [json] goes back as it came. */
internal class AllowedTool(val m: MachineCalls, val config: JsonObject, val json: JsonElement) {
    val name: String get() = json.words("server") + " · " + json.words("tool")
}

/** Only these go, whatever was allowed meanwhile. */
internal fun revokePatch(those: List<JsonElement>): JsonObject = buildJsonObject { put("revokeCodexMcpToolApprovals", JsonArray(those)) }

/** Below the settings of threads: what "Always allow" was said to. Nothing when there is none. */
@Composable
fun AllowedTools(theme: Theme, model: ServerSettings) {
    val all = model.targets.flatMap { (m, c) -> c["settings"].list("codexMcpToolApprovals").map { AllowedTool(m, c, it) } }
    if (all.isEmpty()) return
    val projects = model.projects().associateBy { it.environmentId to it.id }
    fun revoke(those: List<AllowedTool>) = model.send(those.groupBy { it.m }.map { (m, t) -> m to revokePatch(t.map { it.json }) })
    SectionHeader(theme, "T3 Code tools", place = HeaderPlace.Group, count = "${all.size} always allowed")
    CardGroup(theme) {
        Column {
            all.forEachIndexed { i, a ->
                val where = listOfNotNull(projects[a.m.environmentId to a.json.words("projectId")]?.name, a.json.text("instanceId"), a.m.name.takeIf { model.all.size > 1 }).joinToString(" · ")
                SettingRow(theme, a.name, where, i > 0) { Button(theme, "Revoke", small = true, enabled = !model.busy && !isManaged(a.config, "codexMcpToolApprovals")) { revoke(listOf(a)) } }
            }
        }
    }
    if (all.size > 1) Button(theme, "Reset all", Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), small = true, enabled = !model.busy) { revoke(all) }
}
