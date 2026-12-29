package dev.terncode.design.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.terncode.design.icons.Brand
import dev.terncode.design.icons.AccountBadge
import dev.terncode.design.icons.AccountIcon
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.IconShape
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tap
import dev.terncode.design.press.tapToggle
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.design.tokens.hairline

enum class ChipTone { Plain, Accent }

private val ChipPress = PressLook(radius = 18.dp)

/** `.chip`: 36 dp, touch area 48. [start] is smaller in the composer (9 dp) and with an avatar (7 dp) in [lead]. */
@Composable
fun Chip(
    theme: Theme,
    text: String,
    modifier: Modifier = Modifier,
    tone: ChipTone = ChipTone.Plain,
    icon: IconShape? = null,
    start: Dp = 13.dp,
    end: Dp = 13.dp,
    gap: Dp = 6.dp,
    lead: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    val ink = when (tone) {
        ChipTone.Plain -> theme.text.secondary
        ChipTone.Accent -> theme.accent.text
    }
    val fill = when (tone) {
        ChipTone.Plain -> Color.Transparent
        ChipTone.Accent -> theme.accent.subtle
    }
    Row(
        modifier
            .tap(theme, ChipPress, onClick = onClick)
            .surface(fill, if (tone == ChipTone.Plain) theme.stroke.subtle else Color.Transparent, 18.dp)
            .defaultMinSize(minHeight = 36.dp)
            .padding(start = start, end = end),
        Arrangement.spacedBy(gap, Alignment.CenterHorizontally),
        Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon, ink, size = 16.dp)
        if (lead != null) lead()
        Text(text, Type.labelL, ink, maxLines = 1)
    }
}

/** `.pilltog`: a toggle with an icon and a word, 40 dp. */
@Composable
fun PillToggle(
    theme: Theme,
    text: String,
    icon: IconShape,
    checked: Boolean,
    modifier: Modifier = Modifier,
    onChange: (Boolean) -> Unit,
) {
    val ink = if (checked) theme.accent.text else theme.text.secondary
    Row(
        modifier
            .tapToggle(theme, checked, PillPress, onChange = onChange)
            .surface(
                if (checked) theme.accent.subtle else Color.Transparent,
                if (checked) Color.Transparent else theme.stroke.strong,
                20.dp,
            )
            .height(40.dp)
            .padding(start = 11.dp, end = 15.dp),
        Arrangement.spacedBy(8.dp),
        Alignment.CenterVertically,
    ) {
        Icon(icon, ink, size = 18.dp)
        Text(text, Type.labelL, ink, maxLines = 1)
    }
}

private val PillPress = PressLook(radius = 20.dp)

/** One half of a [SplitChip]. [label] is what a screen reader says. */
class SplitPart(val text: String, val label: String, val onClick: () -> Unit)

private val WholePress = PressLook(radius = 17.dp)
private val LeftPress = PressLook(radius = 17.dp, endRadius = 4.dp)
private val RightPress = PressLook(radius = 4.dp, endRadius = 17.dp)

/** `.mchip`: model on the left, effort on the right, one outline. [marks] are the toggles that are on. */
@Composable
fun SplitChip(
    theme: Theme,
    brand: Brand,
    first: SplitPart,
    second: SplitPart?,
    modifier: Modifier = Modifier,
    marks: List<IconShape> = emptyList(),
    account: AccountBadge? = null,
    ring: Color = theme.bg.base,
) {
    Row(modifier.surface(Color.Transparent, theme.stroke.subtle, 18.dp).height(36.dp).padding(1.dp)) {
        Row(
            Modifier
                .tap(theme, if (second == null) WholePress else LeftPress, onClick = first.onClick)
                .semantics { contentDescription = first.label }
                .fillMaxHeight()
                .padding(start = 10.dp, end = if (second == null) 13.dp else 9.dp),
            Arrangement.spacedBy(5.dp),
            Alignment.CenterVertically,
        ) {
            AccountIcon(theme, brand, account, ring = ring)
            Text(first.text, Type.labelL, theme.text.primary, maxLines = 1)
            for (m in marks) Icon(m, theme.text.secondary, size = 14.dp)
        }
        if (second != null) SplitEnd(theme, second)
    }
}

@Composable
private fun SplitEnd(theme: Theme, part: SplitPart) {
    val line = theme.stroke.subtle
    Row(
        Modifier
            .drawWithContent {
                drawContent()
                val w = hairline()
                drawLine(line, Offset(w / 2, 0f), Offset(w / 2, size.height), w)
            }
            .tap(theme, RightPress, onClick = part.onClick)
            .semantics { contentDescription = part.label }
            .fillMaxHeight()
            .padding(start = 10.dp, end = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) { Text(part.text, Type.labelL, theme.text.secondary, maxLines = 1) }
}
