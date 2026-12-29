// The initials that tell two accounts of one kind of agent apart follow T3 Code apps/mobile/src/components/ProviderIcon.tsx
// (ProviderInstanceIcon) and packages/client-runtime/src/state/providerInstanceDisplay.ts (providerInstanceTabMetrics,
// providerAccentForegroundColor) at bd8b92385 (MIT, see NOTICE).
package dev.terncode.design.icons

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Text
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type

/** Which account of an agent: [initials] of its name, on [accent] where the user gave it a colour (ARGB). */
@Immutable
data class AccountBadge(val initials: String, val accent: Int? = null)

/**
 * [brand] with the initials of [account] over its lower right, as T3's tab. [ring]: what it stands on. [hangs]: it takes no
 * room beside the mark, for a column of marks where what follows must line up. [says]: read out where nothing beside it names
 * the account.
 */
@Composable
fun AccountIcon(theme: Theme, brand: Brand, account: AccountBadge?, modifier: Modifier = Modifier, size: Dp = 18.dp, ring: Color = theme.bg.base, hangs: Boolean = false, says: Boolean = false) {
    if (account == null) return BrandIcon(theme, brand, modifier, size)
    Layout(
        content = {
            BrandIcon(theme, brand, size = size)
            Tab(theme, account, ring, says)
        },
        modifier = modifier,
    ) { parts, constraints ->
        val free = constraints.copy(minWidth = 0, minHeight = 0)
        val mark = parts[0].measure(free)
        val tab = parts[1].measure(free)
        val beside = mark.width - OVER.roundToPx()
        val x = if (hangs) minOf(beside, mark.width + HANGS.roundToPx() - tab.width) else beside
        layout(if (hangs) mark.width else x + tab.width, mark.height) {
            mark.placeRelative(0, 0)
            tab.placeRelative(x, mark.height + DROP.roundToPx() - tab.height)
        }
    }
}

@Composable
private fun Tab(theme: Theme, account: AccountBadge, ring: Color, says: Boolean) {
    val fill = account.accent?.let { Color(it) } ?: if (theme.dark) Color(0xFF454545) else Color(0xFFE4E4E7)
    Text(
        account.initials, Letters, if (fill.luminance() >= 0.179f) Color.Black else Color.White,
        Modifier
            .clearAndSetSemantics { if (says) contentDescription = "Account ${account.initials}" }
            .drawBehind {
                val r = RING.toPx()
                val round = ROUND.toPx()
                drawRoundRect(ring, Offset(-r, -r), Size(this.size.width + r * 2, this.size.height + r * 2), CornerRadius(round + r))
                drawRoundRect(fill, Offset.Zero, this.size, CornerRadius(round))
            }
            .padding(horizontal = 3.dp),
        maxLines = 1,
    )
}

private val Letters = Type.ui(9f, 12f, 700, 0.3f)
private val OVER = 4.dp
private val DROP = 3.dp
private val HANGS = 7.dp
private val RING = 1.5.dp
private val ROUND = 4.dp
