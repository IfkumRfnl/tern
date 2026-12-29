// Follows T3 Code apps/mobile/src/state/queued-run-edit.ts (existingAttachments, removedExistingAttachment) at
// 678a906e (MIT, see NOTICE).
package dev.terncode.feature.composer

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type

/** The files of the queued message being edited: one removed here goes no more when it is saved. */
@Composable
internal fun QueuedFilesRow(theme: Theme, mode: AnswerMode) {
    val files = mode.files ?: return
    if (files.isEmpty()) return
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, bottom = 4.dp), Arrangement.spacedBy(6.dp)) {
        for (file in files.toList()) {
            Row(Modifier.widthIn(max = 200.dp).surface(theme.bg.inset, theme.stroke.subtle, Radius.input).padding(start = 10.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                Icon(Icons.File, theme.text.secondary, size = 14.dp)
                Text(file.name, Type.labelM, theme.text.primary, Modifier.weight(1f, fill = false), maxLines = 1)
                IconButton(theme, Icons.Close, "Remove ${file.name}", size = 14.dp) { files.remove(file) }
            }
        }
    }
}
