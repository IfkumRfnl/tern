package dev.terncode.feature.composer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.terncode.design.icons.Icon
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.Text
import dev.terncode.design.icons.Icons
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type

/** T3's `CaptainDraftNotice` (apps/mobile/src/features/threads/CaptainDraftNotice.tsx at b8e36dc67, MIT, see NOTICE). */
@Composable
internal fun CaptainDraftNotice(theme: Theme, onDismiss: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
        Arrangement.spacedBy(10.dp),
        Alignment.CenterVertically,
    ) {
        Icon(Icons.Captain, theme.text.secondary, size = 18.dp)
        Text("This thread starts as a captain. It runs other threads for you and messages you when it matters.", Type.labelM, theme.text.secondary, Modifier.weight(1f))
        IconButton(theme, Icons.Close, "Start an ordinary thread", onClick = onDismiss)
    }
}
