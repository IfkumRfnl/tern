// Follows the "Microphones" of T3 Code apps/mobile/src/features/settings/SettingsVoiceRouteScreen.tsx at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.voice

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.CardGroup
import dev.terncode.design.components.HeaderPlace
import dev.terncode.design.components.SectionHeader
import dev.terncode.design.components.Text
import dev.terncode.design.components.divider
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.Choice
import dev.terncode.design.page.PageWords
import dev.terncode.design.page.choose
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type

/** Which microphone is preferred. A tap on one moves it or forgets it. */
@Composable
fun MicrophoneRows(theme: Theme, order: List<Microphone>, overlays: Overlays, onOrder: (List<Microphone>) -> Unit) = Column {
    SectionHeader(theme, "Microphones", place = HeaderPlace.Group)
    CardGroup(theme) {
        order.forEachIndexed { i, m ->
            TallRow(theme, m.title, if (m.name.isEmpty()) m.kind.says else if (m.kind == MicrophoneKind.Wired) "Wired" else "Bluetooth", if (i > 0) Modifier.divider(theme, 16.dp) else Modifier, onClick = { move(overlays, order, i, onOrder) }) {
                Text("${i + 1}", Type.labelM, theme.text.tertiary, maxLines = 1)
            }
        }
    }
    PageWords(theme, "A recording takes the first connected microphone of this list. A wired or Bluetooth microphone gets its name here the first time you dictate with it. Android may still take another one if it cannot reach this. The phone's own speech service chooses for itself.")
}

private fun move(overlays: Overlays, order: List<Microphone>, at: Int, onOrder: (List<Microphone>) -> Unit) {
    val m = order[at]
    fun to(place: Int) = onOrder(order.toMutableList().apply { add(place, removeAt(at)) })
    overlays.choose(m.title, buildList<Choice<() -> Unit>> {
        if (at > 0) add(Choice({ to(0) }, "Move to the top", icon = Icons.ArrowUp))
        if (at > 1) add(Choice({ to(at - 1) }, "Move up", icon = Icons.ArrowUp))
        if (at < order.lastIndex) add(Choice({ to(at + 1) }, "Move down", icon = Icons.ArrowDown))
        if (m.name.isNotEmpty()) add(Choice({ onOrder(order - m) }, "Forget", icon = Icons.Trash, danger = true))
    }, find = false) { it() }
}
