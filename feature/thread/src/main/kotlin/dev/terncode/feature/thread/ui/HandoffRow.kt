// Follows T3 Code apps/mobile/src/features/threads/thread-handoff-row.tsx (ThreadHandoffDivider, HandoffEndpoint) at
// bd8b92385 (MIT, see NOTICE). Tern has its icon and words where its other notes have theirs.
package dev.terncode.feature.thread.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.terncode.design.press.PressLook
import dev.terncode.design.components.Text
import dev.terncode.design.press.tap
import dev.terncode.design.icons.AccountBadge
import dev.terncode.design.icons.AccountIcon
import dev.terncode.design.icons.Brands
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.feature.thread.model.Agents
import dev.terncode.feature.thread.model.Handoff
import dev.terncode.feature.thread.model.HandoffEnd

/** How the machine calls one side of a handoff: [label] its model, [account] whose it is, [badge] where the kind of agent has more than one. */
@Immutable
data class HandoffName(val driver: String, val label: String, val account: String, val badge: AccountBadge? = null)

/** Who knows the machine's accounts. */
interface HandoffNames {
    fun handoffName(end: HandoffEnd): HandoffName = HandoffName(end.instance, end.model.ifEmpty { null }?.let(Agents::modelName) ?: end.instance, end.instance)

    /** A tap: whose account it is. */
    fun sayAccount(name: HandoffName) = Unit
}

internal val LocalHandoffNames = staticCompositionLocalOf<HandoffNames> { object : HandoffNames {} }

@Composable
internal fun HandoffRow(theme: Theme, label: String, ends: Handoff, bad: Boolean, modifier: Modifier = Modifier) {
    val ink = if (bad) theme.status.dangerText else theme.text.tertiary
    Row(modifier.fillMaxWidth().padding(start = 18.dp, end = 16.dp), Arrangement.spacedBy(10.dp)) {
        Box(Modifier.heightIn(min = ROW), Alignment.Center) { Icon(Icons.Steer, ink, size = 16.dp) }
        FlowRow(Modifier.weight(1f), Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.heightIn(min = ROW), Alignment.Center) { Text(label, Type.labelL, if (bad) theme.status.dangerText else theme.text.secondary, maxLines = 1) }
            for (end in ends.from) End(theme, end)
            if (ends.from.isNotEmpty()) Text("→", Type.labelL, ink)
            End(theme, ends.to)
        }
    }
}

@Composable
private fun End(theme: Theme, end: HandoffEnd) {
    if (end.instance.isEmpty() && end.model.isEmpty()) return Text("new model", Type.labelL, theme.text.secondary)
    val names = LocalHandoffNames.current
    val name = names.handoffName(end)
    Row(
        Modifier.tap(theme, Press, label = "${name.label}, show the account") { names.sayAccount(name) }.heightIn(min = ROW).padding(horizontal = 4.dp),
        Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
    ) {
        AccountIcon(theme, Brands.of(name.driver, end.model), name.badge, size = 14.dp)
        Text(name.label, Type.labelL, theme.text.secondary, maxLines = 1)
    }
}

private val Press = PressLook(radius = 8.dp)
private val ROW = 32.dp
