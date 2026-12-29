package dev.terncode.feature.composer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.Text
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type

/**
 * T3's `FreshSessionNotice` (apps/mobile/src/features/threads/FreshSessionNotice.tsx at 678a906e, MIT, see NOTICE): after `/clear`,
 * what the next message does, and the way back.
 */
@Composable
internal fun FreshSessionNotice(theme: Theme, onKeep: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
        Arrangement.spacedBy(8.dp),
        Alignment.CenterVertically,
    ) {
        Text("Your next message starts a fresh session. The agent won't see earlier messages in this thread.", Type.labelM, theme.text.secondary, Modifier.weight(1f))
        Button(theme, "Keep the current session", small = true, onClick = onKeep)
    }
}
