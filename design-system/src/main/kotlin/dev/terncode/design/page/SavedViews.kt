package dev.terncode.design.page

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import dev.terncode.design.components.Chip
import dev.terncode.design.components.ChipTone
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.tokens.Theme

/** Named filters of a list, kept on the phone. */
@Stable
interface SavedViews {
    /** Name and filter. */
    val all: List<Pair<String, String>>
    fun save(name: String, filter: String)
    fun remove(name: String)
}

/** [now]: the filter as it stands; [plain]: it filters nothing. */
@Composable
fun ViewsChip(theme: Theme, views: SavedViews, overlays: Overlays, now: String, plain: Boolean, onPick: (String) -> Unit) {
    val here = views.all.firstOrNull { it.second == now }
    if (views.all.isEmpty() && plain) return
    Chip(theme, here?.first ?: "Views", tone = if (here != null) ChipTone.Accent else ChipTone.Plain, icon = Icons.Star) {
        val choices = buildList<Choice<() -> Unit>> {
            for ((name, filter) in views.all) add(Choice({ onPick(filter) }, name, selected = filter == now))
            if (here == null && !plain) add(Choice({ overlays.ask("Save this view", "Name", "Save") { views.save(it.trim().take(60), now) } }, "Save this view", icon = Icons.Plus))
            if (here != null) add(Choice({ views.remove(here.first) }, "Remove ${here.first}", icon = Icons.Trash))
        }
        overlays.choose("Views", choices, find = false) { it() }
    }
}
