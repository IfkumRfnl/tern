package dev.terncode.feature.composer.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.icons.AccountIcon
import dev.terncode.design.icons.Brands
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.IconShape
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.SheetRest
import dev.terncode.design.overlay.SheetState
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tap
import dev.terncode.design.press.tapSelectable
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.feature.composer.model.ModelTile

/** `.tiles`: three columns; the tiles of a row are as high as the highest. */
@Composable
internal fun TileGrid(theme: Theme, model: RunSheet, sheet: SheetState) {
    Layout(
        content = {
            for (tile in model.shown) key(tile.key) { ModelTileView(theme, model.run, tile) }
            AllTile(theme) { sheet.go(SheetRest.Full) }
        },
    ) { tiles, c ->
        val gap = 8.dp.roundToPx()
        val width = (c.maxWidth - 2 * gap) / 3
        val rows = tiles.chunked(3).map { row ->
            val high = row.maxOf { it.minIntrinsicHeight(width) }
            row.map { it.measure(Constraints.fixed(width, high)) }
        }
        layout(c.maxWidth, rows.sumOf { it[0].height } + gap * (rows.size - 1)) {
            var y = 0
            for (row in rows) {
                row.forEachIndexed { i, p -> p.placeRelative(i * (width + gap), y) }
                y += row[0].height + gap
            }
        }
    }
}

private val TilePress = PressLook(radius = Radius.input)

@Composable
private fun ModelTileView(theme: Theme, run: RunControl, tile: ModelTile) {
    val on = run.key == tile.key
    val model = run.models.catalog.orUnknown(tile.key)
    val effort = if (on) run.effort?.value.orEmpty() else tile.effort
    val quiet = if (on) theme.accent.text else theme.text.tertiary
    Column(
        Modifier
            .tapSelectable(theme, on, TilePress) { run.choose(tile.key, tile.selection.takeIf { !on && it.options.isNotEmpty() }) }
            .semantics { contentDescription = listOf(model.shown, if (tile.favorite) "favourite" else effort).filter { it.isNotEmpty() }.joinToString(", ") }
            .surface(
                if (on) theme.accent.subtle else Color.Transparent,
                if (on) theme.accent.base else theme.stroke.subtle,
                Radius.input,
            )
            .tileShape(),
        Arrangement.SpaceBetween,
    ) {
        TileTop({ AccountIcon(theme, Brands.of(run.models.catalog.driver(tile.key), tile.key.model), run.models.badges[tile.key.instanceId], size = 20.dp, ring = theme.bg.overlay) }) {
            if (tile.favorite) {
                Icon(Icons.Star, quiet, size = 12.dp, weight = 1.7f, filled = true)
            } else {
                Text(effort, Type.labelS, quiet, maxLines = 1)
            }
        }
        Text(model.shown, Type.labelL, if (on) theme.accent.text else theme.text.primary)
    }
}

@Composable
private fun AllTile(theme: Theme, onClick: () -> Unit) {
    Column(
        Modifier.tap(theme, TilePress, onClick = onClick).surface(Color.Transparent, theme.stroke.subtle, Radius.input).tileShape(),
        Arrangement.SpaceBetween,
    ) {
        TileTop({ Icon(Icons.Cube, theme.text.tertiary, size = 18.dp) }) { Icon(Icons.ChevronRight, theme.text.tertiary, size = 16.dp) }
        Text("All models", Type.labelL, theme.text.secondary)
    }
}

/** `.tile`: 8, 8, 7, 9 inside the border. */
private fun Modifier.tileShape() = defaultMinSize(minHeight = 60.dp).padding(start = 10.dp, top = 9.dp, end = 9.dp, bottom = 8.dp)

@Composable
private fun TileTop(mark: @Composable () -> Unit, end: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().defaultMinSize(minHeight = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        mark()
        Spacer(Modifier.weight(1f))
        end()
    }
}
