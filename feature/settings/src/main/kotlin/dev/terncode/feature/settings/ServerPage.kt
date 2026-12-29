package dev.terncode.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.CardGroup
import dev.terncode.design.components.Chip
import dev.terncode.design.components.HeaderPlace
import dev.terncode.design.components.SectionHeader
import dev.terncode.design.components.Text
import dev.terncode.design.components.Toggle
import dev.terncode.design.components.divider
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.Choice
import dev.terncode.design.page.Page
import dev.terncode.design.page.PageWords
import dev.terncode.design.page.ask
import dev.terncode.design.page.choose
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** A row of settings: words on the left, a control on the right. */
@Composable
internal fun SettingRow(theme: Theme, title: String, about: String, divided: Boolean, enabled: Boolean = true, onClick: (() -> Unit)? = null, end: @Composable () -> Unit) {
    val line = if (divided) Modifier.divider(theme, 16.dp) else Modifier
    Row(
        (if (onClick == null || !enabled) line else line.tap(theme, onClick = onClick)).fillMaxWidth().defaultMinSize(minHeight = 56.dp).padding(horizontal = 16.dp, vertical = 9.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, Type.bodyM, if (enabled) theme.text.primary else theme.text.tertiary)
            if (about.isNotEmpty()) Text(about, Type.labelM, theme.text.tertiary)
        }
        end()
    }
}

/** The machines a page of settings is about, and the project. */
@Composable
internal fun ScopeChip(theme: Theme, model: ServerSettings, overlays: Overlays, projects: Boolean) {
    Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
        Chip(theme, model.title, icon = if (model.project != null) Icons.Folder else Icons.Laptop) {
            val machines = if (model.all.size > 1) listOf(Choice<Pair<String?, ScopeProject?>>(null to null, "All machines", icon = Icons.Laptop, selected = model.environmentId == null)) else emptyList()
            val each = model.all.map { m -> Choice<Pair<String?, ScopeProject?>>(m.environmentId to null, m.name, if (m.online.value) null else "Offline", Icons.Laptop, model.environmentId == m.environmentId && model.project == null) }
            val own = if (projects) model.projects().map { p -> Choice<Pair<String?, ScopeProject?>>(p.environmentId to p, p.name, model.all.firstOrNull { it.environmentId == p.environmentId }?.name, Icons.Folder, model.project == p) } else emptyList()
            overlays.choose("Settings of", machines + each + own) { (id, p) -> model.choose(id, p) }
        }
    }
}

@Composable
fun ServerPage(theme: Theme, kind: ServerPageKind, model: ServerSettings, overlays: Overlays, onBack: () -> Unit, notice: (@Composable () -> Unit)? = null, more: @Composable () -> Unit = {}) {
    LaunchedEffect(model) { model.shown() }
    DisposableEffect(model) { onDispose { model.rest() } }
    val groups = Specs.of(kind)
    Page(theme, kind.title, onBack, busy = model.busy) {
        if (notice != null) item("notice") { notice() }
        item("scope") { ScopeChip(theme, model, overlays, projects = groups.any { g -> g.specs.any { it.scoped } }) }
        if (!model.isThere) {
            item("away") { PageWords(theme, if (model.isPending) "Loading…" else if (model.environmentId == null) "No machine is there." else "${model.title} is not there.") }
            return@Page
        }
        val shown = groups.map { g -> g to g.specs.filter { model.offers(it) && isAsked(model, it) } }.filter { it.second.isNotEmpty() }
        items(shown, { it.first.title }) { (group, specs) ->
            Column {
                SectionHeader(theme, group.title, place = HeaderPlace.Group)
                CardGroup(theme) { Column { specs.forEachIndexed { i, spec -> SpecRow(theme, model, spec, i > 0, overlays) } } }
            }
        }
        if (shown.isEmpty()) item("none") { PageWords(theme, "This machine offers nothing here.") }
        item("more") {
            Column {
                if (model.project == null) more()
                val scoped = groups.flatMap { it.specs }.filter { it.scoped }
                if (model.project != null && scoped.any { model.value(it.key).isOwn }) Box(Modifier.padding(16.dp)) {
                    Button(theme, "Use the machine's settings", Modifier.fillMaxWidth()) { model.clear(scoped) }
                }
            }
        }
    }
}

private fun isAsked(model: ServerSettings, spec: Spec): Boolean = when (spec) {
    is Spec.Words -> spec.whenKey == null || (model.value(spec.whenKey).json as? JsonPrimitive)?.contentOrNull == spec.whenValue
    is Spec.Number -> (model.value(spec.key).json as? JsonPrimitive)?.let { it !is JsonNull && it.contentOrNull?.toIntOrNull() != null } == true
    else -> true
}

@Composable
private fun SpecRow(theme: Theme, model: ServerSettings, spec: Spec, divided: Boolean, overlays: Overlays) {
    val value = model.value(spec)
    val lock = model.lock(spec)
    val enabled = lock == null && !model.busy
    val about = listOf(spec.about, lock.orEmpty(), if (value.isOwn) "Set for this project" else "").filter { it.isNotEmpty() }.joinToString(". ")
    val now = (value.json as? JsonPrimitive)?.contentOrNull
    when (spec) {
        is Spec.Switch -> SettingRow(theme, spec.title, about, divided, lock == null) {
            if (value.isMixed) Text("Mixed", Type.labelM, theme.text.tertiary)
            Toggle(theme, !value.isMixed && spec.isOn(value.json), spec.title, enabled = enabled) { model.set(spec, if (it) spec.on else spec.off) }
        }
        is Spec.Pick -> SettingRow(theme, spec.title, about, divided, lock == null, onClick = {
            if (enabled) overlays.choose(spec.title, spec.choices.map { Choice(it, it.title, it.about.ifEmpty { null }, selected = !value.isMixed && it.value == now) }) { model.set(spec, it.json) }
        }) {
            val words = if (value.isMixed) "Mixed" else spec.choices.firstOrNull { it.value == now }?.title ?: now.orEmpty()
            Opens(theme, words)
        }
        is Spec.Words -> SettingRow(theme, spec.title, about, divided, lock == null, onClick = {
            if (enabled) overlays.ask(spec.title, spec.title, "Save", start = if (value.isMixed) "" else now.orEmpty(), about = spec.about, long = spec.long, mayBeEmpty = true) { model.set(spec, JsonPrimitive(it)) }
        }) { Opens(theme, if (value.isMixed) "Mixed" else now.orEmpty().lineSequence().first().take(24)) }
        is Spec.Number -> SettingRow(theme, spec.title, about, divided, lock == null, onClick = {
            if (enabled) overlays.ask(spec.title, "${spec.least} to ${spec.most} ${spec.unit}", "Save", start = now.orEmpty()) { typed ->
                val n = typed.toIntOrNull()
                if (n != null && n in spec.least..spec.most) model.set(spec, JsonPrimitive(n)) else overlays.toast("A number from ${spec.least} to ${spec.most}")
            }
        }) { Opens(theme, if (value.isMixed) "Mixed" else "$now ${spec.unit}") }
    }
}

@Composable
internal fun Opens(theme: Theme, value: String) = Row(Modifier.semantics { stateDescription = value }, Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
    if (value.isNotEmpty()) Text(value, Type.labelM, theme.text.secondary, maxLines = 1)
    Icon(Icons.ChevronRight, theme.text.tertiary, size = 16.dp)
}
