package dev.terncode.feature.composer.settings

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Chip
import dev.terncode.design.components.ChipTone
import dev.terncode.design.components.HeaderPlace
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.SectionHeader
import dev.terncode.design.components.Text
import dev.terncode.design.components.TextField
import dev.terncode.design.icons.BrandIcon
import dev.terncode.design.icons.Brands
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.SheetRest
import dev.terncode.design.overlay.SheetState
import dev.terncode.design.overlay.sheetBottom
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.design.tokens.hairline
import dev.terncode.feature.composer.model.CatalogModel

/** `.rall`: chips, one line per model, search at the thumb. Choosing goes back to the half rest: effort is the next tap. */
@Composable
internal fun AllModels(theme: Theme, model: RunSheet, sheet: SheetState, modifier: Modifier) {
    val run = model.run
    val list = model.list
    val models = run.models
    val index = remember(models.catalog, models.favorites, models.hidden) { ModelIndex(models) }
    val filter = ModelFilter(list.find.text.toString(), list.driver, list.open, list.favorites)
    val items = remember(index, filter) { index.items(filter) }
    val choose = { m: CatalogModel ->
        if (run.choose(m.key)) {
            model.refresh()
            sheet.go(SheetRest.Half)
        }
    }
    Column(modifier.fillMaxSize()) {
        AllHead(theme) { sheet.go(SheetRest.Half) }
        DriverChips(theme, run, list)
        ModelRows(theme, items, filter, run, list, choose, Modifier.weight(1f))
        FindField(theme, list) {
            if (filter.query.isNotBlank()) firstRow(items)?.let { models.catalog[it] }?.let(choose)
        }
    }
}

@Composable
private fun AllHead(theme: Theme, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp).padding(start = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(theme, Icons.Back, "Back to run settings", size = 22.dp, onClick = onBack)
        Text("All models", Type.titleM, theme.text.primary, Modifier.weight(1f).semantics { heading() }, maxLines = 1)
    }
}

@Composable
private fun DriverChips(theme: Theme, run: RunControl, list: ModelListState) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 16.dp, top = 6.dp, end = 16.dp, bottom = 8.dp),
        Arrangement.spacedBy(8.dp),
    ) {
        val wide = Modifier.defaultMinSize(minWidth = 48.dp)
        fun tone(on: Boolean) = if (on) ChipTone.Accent else ChipTone.Plain
        if (run.models.favorites.isNotEmpty()) Chip(theme, "Favorites only", wide.selectedAs(list.favorites), tone(list.favorites)) { list.favorites = !list.favorites }
        Chip(theme, "All", wide.selectedAs(list.driver == null), tone(list.driver == null)) { list.driver = null }
        for (d in run.models.catalog.drivers) key(d.driver) {
            val on = list.driver == d.driver
            Chip(theme, d.provider, wide.selectedAs(on), tone(on), start = 10.dp, lead = { BrandIcon(theme, Brands.of(d.driver)) }) { list.driver = d.driver }
        }
    }
}

private fun Modifier.selectedAs(on: Boolean) = semantics { selected = on }

@Composable
private fun ModelRows(
    theme: Theme,
    items: List<ModelItem>,
    filter: ModelFilter,
    run: RunControl,
    list: ModelListState,
    choose: (CatalogModel) -> Unit,
    modifier: Modifier,
) {
    val scroll = rememberLazyListState()
    LaunchedEffect(filter.query, filter.driver, filter.favorites) { scroll.scrollToItem(0) }
    if (items.isEmpty()) {
        Box(modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 24.dp), Alignment.TopCenter) {
            Text(if (filter.query.isBlank() && filter.favorites) "No favorite models" else "No model matches “${filter.query.trim()}”", Type.labelL, theme.text.tertiary)
        }
        return
    }
    LazyColumn(modifier.fillMaxWidth(), scroll, PaddingValues(bottom = 8.dp)) {
        items(items, key = { it.key }, contentType = { it::class }) { item ->
            when (item) {
                is ModelItem.Head -> SectionHeader(theme, item.text, place = HeaderPlace.Sheet)
                is ModelItem.Hidden -> HiddenRow(theme, item) { list.toggle(item.driver) }
                is ModelItem.Row -> ModelRow(theme, item, run, choose)
                is ModelItem.Notice -> Text(item.text, Type.labelM, theme.status.warning, Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp))
            }
        }
    }
}

@Composable
private fun HiddenRow(theme: Theme, item: ModelItem.Hidden, onClick: () -> Unit) {
    Row(
        Modifier
            .tap(theme, onClick = onClick)
            .semantics { stateDescription = if (item.open) "Expanded" else "Collapsed" }
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .padding(start = 16.dp, end = 15.dp),
        Arrangement.spacedBy(12.dp),
        Alignment.CenterVertically,
    ) {
        Icon(Icons.EyeOff, theme.text.tertiary, size = 18.dp)
        Row(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
            Text("Hidden", Type.labelL, theme.text.secondary, maxLines = 1)
            Text(item.count.toString(), Type.labelL, theme.text.tertiary, maxLines = 1)
        }
        Icon(Icons.ChevronDown, theme.text.secondary, size = 18.dp)
    }
}

private val FindKeys = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Done)

@Composable
private fun FindField(theme: Theme, list: ModelListState, onDone: () -> Unit) {
    val line = theme.stroke.subtle
    Box(
        Modifier
            .fillMaxWidth()
            .drawBehind { drawRect(line, Offset.Zero, Size(size.width, hairline())) }
            .sheetBottom(12.dp, keyboard = true)
            .padding(start = 12.dp, top = 9.dp, end = 12.dp),
    ) { TextField(theme, list.find, "Find a model", icon = Icons.Search, keyboard = FindKeys, onDone = onDone) }
}
