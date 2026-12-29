package dev.terncode.feature.composer.settings

import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import dev.terncode.design.icons.EffortBars
import dev.terncode.design.icons.IconShape
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.MenuAlign
import dev.terncode.design.overlay.MenuItem
import dev.terncode.design.overlay.MenuPlace
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.overlay.ToastAction
import dev.terncode.feature.composer.ComposerStore
import dev.terncode.feature.composer.model.Access
import dev.terncode.feature.composer.model.CatalogModel
import dev.terncode.feature.composer.model.ComposerAction
import dev.terncode.feature.composer.model.FAST
import dev.terncode.feature.composer.model.ModelKey
import dev.terncode.feature.composer.model.InfoControl
import dev.terncode.feature.composer.model.ModelSelection
import dev.terncode.feature.composer.model.Models
import dev.terncode.feature.composer.model.OptionValue
import dev.terncode.feature.composer.model.RunControls
import dev.terncode.feature.composer.model.RunSettings
import dev.terncode.feature.composer.model.SERVICE_TIER
import dev.terncode.feature.composer.model.SelectControl
import dev.terncode.feature.composer.model.ToggleControl
import dev.terncode.feature.composer.model.ULTRACODE
import dev.terncode.feature.composer.model.showsAccess
import dev.terncode.feature.composer.model.accessChoices
import dev.terncode.feature.composer.model.canPick
import dev.terncode.feature.composer.model.pick
import dev.terncode.feature.composer.model.recents
import dev.terncode.feature.composer.model.runControls
import dev.terncode.feature.composer.model.withOption
import androidx.compose.ui.unit.dp

/** Every change of the run settings, from the chips and from the sheet. Each takes effect at once. */
@Stable
class RunControl(private val store: ComposerStore, private val overlays: Overlays) {
    val state get() = store.state
    val run: RunSettings get() = state.run

    /** The line about the session after another provider was chosen. */
    var note by mutableStateOf("")
        private set

    val model: CatalogModel by derivedStateOf { state.models.catalog.orUnknown(state.run.model.key) }
    val controls: RunControls by derivedStateOf { runControls(model, state.run.model, state.models.reported) }

    // One by one, so that a change composes only what shows it.
    val access: List<Access> by derivedStateOf { accessChoices(model) }
    val effort: SelectControl? by derivedStateOf { controls.effort }
    val selects: List<SelectControl> by derivedStateOf { controls.selects }
    val unknown: List<InfoControl> by derivedStateOf { controls.unknown }
    val toggles: List<ToggleControl> by derivedStateOf { controls.toggles }
    val accessNow: Access by derivedStateOf { state.run.access }

    /** Read apart from the rest of the state: another effort does not compose the access row anew. */
    val accessDenied: Map<Access, String> by derivedStateOf { state.models.accessDenied }
    val key: ModelKey by derivedStateOf { state.run.model.key }
    val models: Models by derivedStateOf { state.models }
    val showsAccess: Boolean by derivedStateOf { showsAccess(state.run, state.defaults) }

    private fun set(next: RunSettings, recent: List<ModelSelection> = state.models.recents) {
        if (next != run || recent != state.models.recents) store.send(ComposerAction.SetRun(next, recent))
    }

    /** False when the thread has to stay with its provider. */
    fun choose(key: ModelKey, remembered: ModelSelection? = null): Boolean {
        if (!canPick(state.models, run.model, key)) {
            overlays.toast("This thread cannot change its provider")
            return false
        }
        val picked = pick(state.models, run, key, remembered)
        note = picked.note
        set(picked.run, picked.recents)
        return true
    }

    fun option(id: String, value: OptionValue) = set(run.copy(model = withOption(run.model, model.options, id, value)))

    /** A denied access is not taken: the reason is said instead. One the thread already has stays. */
    fun setAccess(a: Access) {
        val reason = state.models.accessDenied[a]
        if (reason != null && a != run.access) return overlays.toast(reason)
        set(run.copy(access = a))
    }

    fun saveDefaults() {
        store.send(ComposerAction.SaveDefaults(run))
        overlays.toast("Saved as the default")
    }

    fun reset() {
        val to = state.defaults
        if (!canPick(state.models, run.model, to.model.key)) {
            overlays.toast("This thread cannot change its provider")
            return
        }
        note = ""
        set(to, recents(state.models, run.model, to.model.key))
    }

    fun favorite(key: ModelKey) = store.send(ComposerAction.Favorite(key, key !in state.models.favorites))

    fun hide(key: ModelKey, on: Boolean) {
        store.send(ComposerAction.Hide(key, on))
        overlays.toast(if (on) "Hidden" else "Shown", ToastAction("Undo") { store.send(ComposerAction.Hide(key, !on)) })
    }

    fun rowMenu(m: CatalogModel, at: Rect) {
        val star = m.key in state.models.favorites
        val hidden = m.key in state.models.hidden
        val items = listOf(
            MenuItem.Action(if (star) "Remove favourite" else "Add favourite", Icons.Star) { favorite(m.key) },
            MenuItem.Action(if (hidden) "Show in lists" else "Hide from lists", if (hidden) Icons.Eye else Icons.EyeOff) { hide(m.key, !hidden) },
        )
        overlays.openMenu(at, items, MenuPlace(head = m.shown))
    }

    /** [after] hears when the settings went back to the default. */
    fun moreMenu(at: Rect, after: () -> Unit) {
        val items = listOf(
            MenuItem.Action("Use as default for new threads", Icons.Check) { saveDefaults() },
            MenuItem.Action("Reset to default", Icons.Undo) {
                reset()
                after()
            },
        )
        overlays.openMenu(at, items, MenuPlace(MenuAlign.End))
    }

    /** The highest at the top, as in the prototype: the nearest to the thumb is the lowest. */
    fun effortMenu(at: Rect) {
        val effort = controls.effort ?: return
        val items = effort.choices.mapIndexed { i, c ->
            MenuItem.Action(
                c.label,
                selected = i == effort.selected,
                lead = { ink -> EffortBars(i + 1, effort.choices.size, ink, size = 20.dp) },
            ) { option(effort.id, OptionValue.Text(c.id)) }
        }
        overlays.openMenu(at, items.reversed(), MenuPlace(MenuAlign.Center, up = true, width = 176.dp))
    }

    fun selectMenu(s: SelectControl, at: Rect) {
        val items = s.choices.mapIndexed { i, c ->
            MenuItem.Action(c.label, sub = c.description, selected = i == s.selected) { option(s.id, OptionValue.Text(c.id)) }
        }
        overlays.openMenu(at, items, MenuPlace(MenuAlign.End, up = true, head = s.label))
    }

    fun accessMenu(at: Rect) {
        val items = access.reversed().map { a ->
            val reason = state.models.accessDenied[a]
            MenuItem.Action(a.label, Icons.Shield, reason ?: a.says, selected = run.access == a, dimmed = reason != null) { setAccess(a) }
        }
        overlays.openMenu(at, items, MenuPlace(MenuAlign.Center, up = true, width = 300.dp))
    }
}

internal fun toggleIcon(id: String): IconShape = when (id) {
    FAST, SERVICE_TIER -> Icons.Bolt
    ULTRACODE -> Icons.Stack
    "thinking" -> Icons.Thought
    else -> Icons.Tag
}
