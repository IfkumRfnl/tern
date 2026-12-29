package dev.terncode.design.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.IconShape
import dev.terncode.design.icons.Icons
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Space
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.design.tokens.edge
import dev.terncode.design.tokens.hairline

/** Where a [SectionHeader] stands: the paddings of `.ish`, `.lh` and `.gh`. */
enum class HeaderPlace { List, ListTop, Sheet, Group }

/** Sentence case, 12/16, with a quiet count. */
@Composable
fun SectionHeader(
    theme: Theme,
    text: String,
    modifier: Modifier = Modifier,
    count: String? = null,
    place: HeaderPlace = HeaderPlace.List,
) {
    val padded = when (place) {
        HeaderPlace.List -> modifier.padding(start = 16.dp, top = 18.dp, end = 16.dp, bottom = 6.dp)
        HeaderPlace.ListTop -> modifier.padding(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 6.dp)
        HeaderPlace.Sheet -> modifier.padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 8.dp)
        HeaderPlace.Group -> modifier.padding(start = 20.dp, top = 20.dp, end = 20.dp, bottom = 8.dp)
    }
    Row(padded.semantics(mergeDescendants = true) { heading() }, Arrangement.spacedBy(6.dp)) {
        Text(text, Type.labelS, theme.text.secondary, maxLines = 1)
        if (count != null) Text(count, Type.labelS, theme.text.tertiary, maxLines = 1)
    }
}

private val CardShape = RoundedCornerShape(Radius.card)

/** `.card`: a group of rows. Rows draw their own divider. */
@Composable
fun CardGroup(theme: Theme, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(
        modifier
            .padding(horizontal = Space.gutter)
            .fillMaxWidth()
            .surface(theme.bg.raised, theme.stroke.subtle, Radius.card)
            .clip(CardShape) // the press overlay of the first and last row
            .padding(1.dp),
    ) { content() }
}

/** The line above a row in a card, starting at [inset]: 48 dp after a row with an icon, else 16. */
fun Modifier.divider(theme: Theme, inset: Dp): Modifier {
    val color = theme.stroke.subtle
    return drawWithContent {
        drawContent()
        val x = inset.toPx()
        drawRect(color, Offset(x, 0f), Size(size.width - x, hairline()))
    }
}

/**
 * `.li`: 56 dp or more, 6/16 padding, gap 12. [end] holds a value, a toggle or a check. The whole row is one tap target
 * when [onClick] is set; without it a control in [end] keeps its own.
 */
@Composable
fun ListRow(
    theme: Theme,
    title: String,
    modifier: Modifier = Modifier,
    icon: IconShape? = null,
    sub: String? = null,
    onClick: (() -> Unit)? = null,
    /** In the place of [icon]: a picture that has its own colours. */
    lead: (@Composable () -> Unit)? = null,
    end: (@Composable RowScope.() -> Unit)? = null,
) {
    Row(
        (if (onClick == null) modifier else modifier.tap(theme, onClick = onClick))
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .padding(horizontal = 16.dp, vertical = 6.dp),
        Arrangement.spacedBy(12.dp),
        Alignment.CenterVertically,
    ) {
        if (lead != null) lead() else if (icon != null) Icon(icon, theme.text.secondary)
        Column(Modifier.weight(1f)) {
            Text(title, Type.bodyM, theme.text.primary, maxLines = 1)
            if (sub != null) Text(sub, Type.labelM, theme.text.tertiary, maxLines = 1)
        }
        if (end != null) end()
    }
}

/** The usual end of a row that opens something. */
@Composable
fun RowScope.OpensEnd(theme: Theme, value: String? = null) {
    if (value != null) Text(value, Type.labelM, theme.text.tertiary, maxLines = 1)
    Icon(Icons.ChevronRight, theme.text.tertiary, size = 16.dp)
}

/** `.bar`: 56 dp, back, title. [line] shows the edge once the content under it has moved; it is read in draw. */
@Composable
fun TopBar(
    theme: Theme,
    title: String,
    modifier: Modifier = Modifier,
    line: () -> Boolean = { false },
    onBack: () -> Unit,
    end: (@Composable RowScope.() -> Unit)? = null,
) {
    val edge = theme.edge
    Row(
        modifier
            .fillMaxWidth()
            .surface(theme.bg.base)
            .drawWithContent {
                drawContent()
                val h = hairline()
                if (edge.alpha > 0f && line()) drawRect(edge, Offset(0f, size.height - h), Size(size.width, h))
            }
            .defaultMinSize(minHeight = 56.dp)
            .padding(horizontal = 4.dp),
        Arrangement.spacedBy(4.dp),
        Alignment.CenterVertically,
    ) {
        IconButton(theme, Icons.Back, "Back", size = 22.dp, onClick = onBack)
        Text(title, Type.titleM, theme.text.primary, Modifier.weight(1f).semantics { heading() }, maxLines = 1)
        if (end != null) end()
    }
}
