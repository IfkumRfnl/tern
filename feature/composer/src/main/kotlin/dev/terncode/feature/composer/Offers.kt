package dev.terncode.feature.composer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Brands
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.IconShape
import dev.terncode.design.icons.Icons
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.feature.composer.search.Suggestion
import dev.terncode.feature.composer.settings.RunControl

private val RowPress = PressLook(radius = Radius.menuItem)

/** Five lines at most, as in the prototype; more are a scroll away. */
private val Highest = (5 * 48 + 14).dp

/** `.pop`: what fits the word at the cursor. The best one is nearest to the thumb. */
@Composable
internal fun Offers(theme: Theme, offers: List<Suggestion>, run: RunControl, onPick: (Suggestion) -> Unit) {
    Column(
        Modifier
            .appear(dy = 8.dp)
            .padding(vertical = 6.dp)
            .fillMaxWidth()
            .surface(theme.bg.overlay, theme.stroke.strong, Radius.card)
            .heightIn(max = Highest)
            .verticalScroll(rememberScrollState(), reverseScrolling = true)
            .padding(7.dp),
    ) {
        for (i in offers.indices.reversed()) key(i) { OfferRow(theme, offers[i], i == 0, run, onPick) }
    }
}

/** Words where the offers would stand. */
@Composable
internal fun OffersNote(theme: Theme, words: String) {
    Box(Modifier.appear(dy = 8.dp).padding(vertical = 6.dp).fillMaxWidth().surface(theme.bg.overlay, theme.stroke.strong, Radius.card).padding(16.dp)) {
        Text(words, Type.bodyM, theme.text.secondary, maxLines = 4)
    }
}

@Composable
private fun OfferRow(theme: Theme, s: Suggestion, best: Boolean, run: RunControl, onPick: (Suggestion) -> Unit) {
    Row(
        Modifier
            .tap(theme, RowPress) { onPick(s) }
            .surface(if (best) theme.accent.subtle else Color.Transparent, radius = Radius.menuItem)
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .padding(end = 12.dp),
        Arrangement.spacedBy(8.dp),
        Alignment.CenterVertically,
    ) {
        Box(Modifier.width(36.dp), Alignment.Center) { Icon(s.icon(run), theme.text.secondary, size = 18.dp) }
        Text(s.label, Type.bodyM, theme.text.primary, Modifier.widthIn(max = 230.dp), maxLines = 1)
        // Tertiary text does not stand on the accent tint (NOTES.md).
        Text(s.about, Type.labelM, if (best) theme.text.secondary else theme.text.tertiary, Modifier.weight(1f), maxLines = 1)
    }
}

private fun Suggestion.icon(run: RunControl): IconShape = when (this) {
    is Suggestion.Command -> Icons.Slash
    is Suggestion.SkillOf -> Icons.Cube
    is Suggestion.Thread -> Icons.Thought
    is Suggestion.Pull -> Icons.PullRequest
    is Suggestion.Path -> if (folder) Icons.Folder else Icons.File
    is Suggestion.Project -> Icons.Folder
    is Suggestion.Machine -> Icons.Server
    is Suggestion.Model -> Brands.of(run.state.models.catalog.driver(model.key), model.key.model).shape
}
