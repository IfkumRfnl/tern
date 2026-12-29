package dev.terncode.feature.composer.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Text
import dev.terncode.design.icons.AccountIcon
import dev.terncode.design.icons.Brands
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Anchor
import dev.terncode.design.overlay.anchor
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.feature.composer.model.CatalogModel

/** `.mr`: 48 dp. */
@Composable
internal fun ModelRow(theme: Theme, item: ModelItem.Row, run: RunControl, choose: (CatalogModel) -> Unit) {
    val m = item.model
    val on = run.key == m.key
    val at = remember { Anchor() }
    val finger = with(LocalDensity.current) { 56.dp.toPx() }
    Layout(
        content = {
            AccountIcon(theme, Brands.of(run.models.catalog.driver(m.key), m.key.model), run.models.badges[m.key.instanceId], size = 20.dp, ring = theme.bg.overlay, hangs = true)
            Text(m.shown, Type.bodyM, if (on) theme.accent.text else theme.text.primary, maxLines = 1)
            Text(item.note, Type.labelS, theme.text.tertiary, maxLines = 1)
            Star(theme, m, item.favorite, run)
            if (on) Icon(Icons.Check, theme.accent.text, size = 18.dp)
        },
        modifier = Modifier
            .anchor(at)
            .tap(theme, onLongClick = { run.rowMenu(m, at.bounds().let { Rect(it.left + finger, it.center.y, it.left + finger, it.center.y) }) }) { choose(m) }
            .semantics { selected = on },
        measurePolicy = ModelRowLayout,
    )
}

/**
 * The star at the right edge, the check before it, whatever the words are; the name up to 60% of the row and the note
 * behind it share what is left. Children: icon, name, note, star, and the check of the model that is chosen.
 */
internal object ModelRowLayout : MeasurePolicy {
    override fun MeasureScope.measure(measurables: List<Measurable>, constraints: Constraints): MeasureResult {
        val width = constraints.maxWidth
        val gap = GAP.roundToPx()
        val free = Constraints()
        val icon = measurables[ICON].measure(free)
        val star = measurables[STAR].measure(free)
        val check = measurables.getOrNull(CHECK)?.measure(free)
        val starX = width - star.width
        val checkX = starX - if (check == null) 0 else gap + check.width
        val nameX = START.roundToPx() + icon.width + gap
        val room = (checkX - gap - nameX).coerceAtLeast(0)
        val name = measurables[NAME].measure(Constraints(maxWidth = minOf(room, width * NAME_PERCENT / 100)))
        val note = measurables[NOTE].measure(Constraints(maxWidth = (room - name.width - gap).coerceAtLeast(0)))
        val height = maxOf(MIN.roundToPx(), name.height, star.height)
        fun middle(h: Int) = (height - h) / 2
        return layout(width, height) {
            icon.placeRelative(START.roundToPx(), middle(icon.height))
            name.placeRelative(nameX, middle(name.height))
            note.placeRelative(nameX + name.width + gap, middle(note.height))
            check?.placeRelative(checkX, middle(check.height))
            star.placeRelative(starX, middle(star.height))
        }
    }

    private const val ICON = 0
    private const val NAME = 1
    private const val NOTE = 2
    private const val STAR = 3
    private const val CHECK = 4
    private const val NAME_PERCENT = 60
    private val START = 16.dp
    private val GAP = 12.dp
    private val MIN = 48.dp
}

@Composable
private fun Star(theme: Theme, m: CatalogModel, on: Boolean, run: RunControl) {
    val haptic = LocalHapticFeedback.current
    val ink = if (on) theme.accent.text else theme.text.tertiary
    Box(
        Modifier
            .tap(theme, PressLook.IconButton) {
                haptic.performHapticFeedback(HapticFeedbackType.ToggleOn)
                run.favorite(m.key)
            }
            .semantics {
                contentDescription = "Favourite, ${m.shown}"
                stateDescription = if (on) "On" else "Off"
            }
            .defaultMinSize(48.dp, 48.dp),
        Alignment.Center,
    ) { Icon(Icons.Star, ink, size = 20.dp, weight = 1.7f, filled = on) }
}
